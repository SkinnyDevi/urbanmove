package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.EXPIRES_AT;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.OUTBOX_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.n;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.s;

import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.rides.infrastructure.out.persistence.item.RideItems;
import com.urbanmove.rides.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Adaptador DynamoDB transaccional de `rides` (`TX-START` y `TX-FINISH`) con candados, idempotencia y outbox. */
public final class DynamoRideWriter implements RideWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoRideWriter.class);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final int DEFAULT_MAX_TX_CONFLICT_RETRIES = 3;
    private static final String NEW_ITEM_CONDITION = "attribute_not_exists(" + PK + ")";
    private static final String ACTIVE_VERSION_CONDITION =
            "attribute_exists(" + PK + ") AND #status = :active AND version = :expected";
    private static final String LOCK_DELETE_CONDITION =
            "attribute_not_exists(" + PK + ") OR rideId = :rideId";

    private final String table;
    private final EventEnvelopes envelopes;
    private final TransactionRetrier transactions;

    public DynamoRideWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes) {
        this(dynamo, table, envelopes, DEFAULT_MAX_TX_CONFLICT_RETRIES, TransactionRetrier::sleep);
    }

    DynamoRideWriter(
            DynamoDbClient dynamo,
            String table,
            EventEnvelopes envelopes,
            int maxTxConflictRetries,
            LongConsumer sleeper) {
        this.table = Objects.requireNonNull(table, "table");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes");
        this.transactions = new TransactionRetrier(
                Objects.requireNonNull(dynamo, "dynamo"),
                maxTxConflictRetries,
                Objects.requireNonNull(sleeper, "sleeper"),
                log);
    }

    @Override
    public StartOutcome start(
            ActiveRide ride,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        // Los índices 0..3 son los que interpreta `startFailure`; el outbox va detrás.
        List<TransactWriteItem> items = new ArrayList<>(List.of(
                insert(RideItems.toItem(ride)),
                insert(RideItems.vehicleRideLockItem(ride)),
                insert(RideItems.userRideLockItem(ride)),
                insert(idempotencyItem(idempotencyKey, idempotencyRecord, now))));
        events.forEach(event -> items.add(insert(outboxItem(event))));

        try {
            transactions.execute(items);
            return new StartOutcome.Created();
        } catch (TransactionInProgressException _) {
            return new StartOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            return startFailure(e);
        }
    }

    @Override
    public FinishOutcome finish(
            FinishedRide ride,
            long expectedVersion,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        // Los índices 0..3 son los que interpreta `finishFailure`; el outbox va detrás.
        List<TransactWriteItem> items = new ArrayList<>(List.of(
                closeActive(ride, expectedVersion),
                deleteLock(RidesTable.vehicleRideKey(ride.vehicleId().value()), ride.rideId().value()),
                deleteLock(RidesTable.userRideKey(ride.userId().value()), ride.rideId().value()),
                insert(idempotencyItem(idempotencyKey, idempotencyRecord, now))));
        events.forEach(event -> items.add(insert(outboxItem(event))));

        try {
            transactions.execute(items);
            return new FinishOutcome.Finished();
        } catch (TransactionInProgressException _) {
            return new FinishOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            return finishFailure(e);
        }
    }

    /** Cualquier condición fallida (idempotencia 3, vehículo 1, usuario 2) pesa más que un `TransactionConflict`. */
    private static StartOutcome startFailure(TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (TransactionRetrier.conditionFailed(reasons, 3)) {
            return new StartOutcome.IdempotencyKeyConflict();
        }
        if (TransactionRetrier.conditionFailed(reasons, 1)) {
            return new StartOutcome.VehicleRideConflict();
        }
        if (TransactionRetrier.conditionFailed(reasons, 2)) {
            return new StartOutcome.UserRideConflict();
        }
        if (TransactionRetrier.hasReason(reasons, TransactionRetrier.TRANSACTION_CONFLICT)) {
            return new StartOutcome.ConcurrentConflict();
        }
        throw failure;
    }

    /** Una condición fallida (idempotencia 3, versión 0, candados 1 y 2) pesa más que un `TransactionConflict`. */
    private static FinishOutcome finishFailure(TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (TransactionRetrier.conditionFailed(reasons, 3)) {
            return new FinishOutcome.IdempotencyKeyConflict();
        }
        if (TransactionRetrier.conditionFailed(reasons, 0)) {
            return new FinishOutcome.VersionConflict();
        }
        if (TransactionRetrier.conditionFailed(reasons, 1)
                || TransactionRetrier.conditionFailed(reasons, 2)
                || TransactionRetrier.hasReason(reasons, TransactionRetrier.TRANSACTION_CONFLICT)) {
            return new FinishOutcome.ConcurrentConflict();
        }
        throw failure;
    }

    private TransactWriteItem insert(Map<String, AttributeValue> item) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table).item(item).conditionExpression(NEW_ITEM_CONDITION))
                .build();
    }

    /** `ACTIVE -> FINISHED` con bloqueo optimista; el ítem nuevo ya no lleva `gsi1pk`/`gsi1sk`. */
    private TransactWriteItem closeActive(FinishedRide ride, long expectedVersion) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(RideItems.toItem(ride))
                        .conditionExpression(ACTIVE_VERSION_CONDITION)
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(":active", s("ACTIVE"), ":expected", n(expectedVersion))))
                .build();
    }

    private TransactWriteItem deleteLock(String pk, String rideId) {
        return TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(pk)))
                        .conditionExpression(LOCK_DELETE_CONDITION)
                        .expressionAttributeValues(Map.of(":rideId", s(rideId))))
                .build();
    }

    private Map<String, AttributeValue> idempotencyItem(
            UUID key, IdempotencyStore.IdempotencyRecord record, Instant now) {
        long ttlEpoch = now.plus(IDEMPOTENCY_TTL).getEpochSecond();
        return Map.of(
                PK, s(RidesTable.idempotencyKey(key.toString())),
                "entityType", s("IDEMPOTENCY"),
                "operation", s(record.operation()),
                "fingerprint", s(record.fingerprint()),
                "resourceId", s(record.resourceId().value()),
                EXPIRES_AT, n(ttlEpoch));
    }

    private Map<String, AttributeValue> outboxItem(EventDispatcher.OutgoingEvent outgoing) {
        EventEnvelopes.SerializedEvent serialized = envelopes.serialize(outgoing);
        return Map.of(
                PK, s(RidesTable.outboxKey(serialized.eventId())),
                "entityType", s("OUTBOX"),
                "eventId", s(serialized.eventId()),
                "eventType", s(serialized.eventType()),
                "correlationId", s(serialized.correlationId()),
                "envelope", s(serialized.envelopeJson()),
                GSI1_PK, s(OUTBOX_PARTITION),
                GSI1_SK, s(serialized.createdAt() + "#" + serialized.eventId()));
    }
}
