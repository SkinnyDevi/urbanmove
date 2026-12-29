package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RideItems.n;
import static com.urbanmove.rides.infrastructure.out.persistence.RideItems.s;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.EXPIRES_AT;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.OUTBOX_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;

import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Adaptador DynamoDB transaccional de `rides` (`TX-START` y `TX-FINISH`) con candados, idempotencia y outbox. */
public final class DynamoRideWriter implements RideWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoRideWriter.class);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final String TRANSACTION_CONFLICT = "TransactionConflict";
    private static final int DEFAULT_MAX_TX_CONFLICT_RETRIES = 3;
    private static final long MIN_CONFLICT_BACKOFF_MS = 20L;
    private static final long MAX_CONFLICT_BACKOFF_MS = 100L;
    private static final String ACTIVE_VERSION_CONDITION =
            "attribute_exists(" + PK + ") AND #status = :active AND version = :expected";
    private static final String LOCK_DELETE_CONDITION =
            "attribute_not_exists(" + PK + ") OR rideId = :rideId";

    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;
    private final int maxTxConflictRetries;
    private final LongConsumer sleeper;

    public DynamoRideWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes) {
        this(dynamo, table, envelopes, DEFAULT_MAX_TX_CONFLICT_RETRIES, DynamoRideWriter::sleep);
    }

    DynamoRideWriter(
            DynamoDbClient dynamo,
            String table,
            EventEnvelopes envelopes,
            int maxTxConflictRetries,
            LongConsumer sleeper) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes");
        if (maxTxConflictRetries < 0) {
            throw new IllegalArgumentException("maxTxConflictRetries must be >= 0");
        }
        this.maxTxConflictRetries = maxTxConflictRetries;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public StartOutcome start(
            Ride.Active ride,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        List<TransactWriteItem> items = new ArrayList<>(5);
        // Índice 0: RIDE#<rideId>
        items.add(put(RideItems.toItem(ride), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 1: VEHICLE#<vehicleId>#RIDE
        items.add(put(RideItems.vehicleRideLockItem(ride), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 2: USER#<userId>#RIDE
        items.add(put(RideItems.userRideLockItem(ride), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 3: IDEMPOTENCY#<key> (TTL 24 h)
        items.add(put(
                idempotencyItem(idempotencyKey, idempotencyRecord, now),
                "attribute_not_exists(" + PK + ")",
                null,
                null));
        // Índice 4+: OUTBOX#<eventId>
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), "attribute_not_exists(" + PK + ")", null, null));
        }

        try {
            executeTransaction(items);
            return new StartOutcome.Created();
        } catch (TransactionInProgressException e) {
            return new StartOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Cualquier ConditionalCheckFailed (idempotencia 3 -> vehículo 1 -> usuario 2) antes que TransactionConflict
            if (failed(reasons, 3)) {
                return new StartOutcome.IdempotencyKeyConflict();
            }
            if (failed(reasons, 1)) {
                return new StartOutcome.VehicleRideConflict();
            }
            if (failed(reasons, 2)) {
                return new StartOutcome.UserRideConflict();
            }
            if (hasReason(reasons, TRANSACTION_CONFLICT)) {
                return new StartOutcome.ConcurrentConflict();
            }
            throw e;
        }
    }

    @Override
    public FinishOutcome finish(
            Ride.Finished ride,
            long expectedVersion,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        List<TransactWriteItem> items = new ArrayList<>(5);
        // Índice 0: RIDE#<rideId> (ACTIVE -> FINISHED, retira gsi1pk/gsi1sk, bloqueo optimista en version)
        items.add(put(
                RideItems.toItem(ride),
                ACTIVE_VERSION_CONDITION,
                Map.of("#status", "status"),
                Map.of(":active", s("ACTIVE"), ":expected", n(expectedVersion))));
        // Índice 1: Delete VEHICLE#<vehicleId>#RIDE
        items.add(deleteLock(
                RidesTable.vehicleRideKey(ride.vehicleId().value()), ride.rideId().value()));
        // Índice 2: Delete USER#<userId>#RIDE
        items.add(deleteLock(
                RidesTable.userRideKey(ride.userId().value()), ride.rideId().value()));
        // Índice 3: IDEMPOTENCY#<key> (TTL 24 h)
        items.add(put(
                idempotencyItem(idempotencyKey, idempotencyRecord, now),
                "attribute_not_exists(" + PK + ")",
                null,
                null));
        // Índice 4+: OUTBOX#<eventId>
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), "attribute_not_exists(" + PK + ")", null, null));
        }

        try {
            executeTransaction(items);
            return new FinishOutcome.Finished();
        } catch (TransactionInProgressException e) {
            return new FinishOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Cualquier ConditionalCheckFailed (idempotencia 3 -> versión 0 -> candados 1/2) antes que TransactionConflict
            if (failed(reasons, 3)) {
                return new FinishOutcome.IdempotencyKeyConflict();
            }
            if (failed(reasons, 0)) {
                return new FinishOutcome.VersionConflict();
            }
            if (failed(reasons, 1) || failed(reasons, 2) || hasReason(reasons, TRANSACTION_CONFLICT)) {
                return new FinishOutcome.ConcurrentConflict();
            }
            throw e;
        }
    }

    /**
     * Reintenta solo conflictos transitorios: `TransactionInProgress` con el mismo `clientRequestToken` (la petición
     * original puede confirmarse) y `TransactionConflict` puro con un token nuevo (la anterior ya se canceló).
     */
    private void executeTransaction(List<TransactWriteItem> items) {
        TransactWriteItemsRequest request = newTransaction(items);
        for (int attempt = 1; ; attempt++) {
            try {
                dynamo.transactWriteItems(request);
                return;
            } catch (TransactionInProgressException e) {
                if (attempt > maxTxConflictRetries) {
                    throw e;
                }
                backOff(attempt, "DynamoDB transaction in progress, retrying with same clientRequestToken");
            } catch (TransactionCanceledException e) {
                List<CancellationReason> reasons = e.cancellationReasons();
                boolean transientConflict =
                        hasReason(reasons, TRANSACTION_CONFLICT) && !hasReason(reasons, CONDITIONAL_CHECK_FAILED);
                if (!transientConflict || attempt > maxTxConflictRetries) {
                    throw e;
                }
                backOff(attempt, "DynamoDB transaction conflict, retrying with new clientRequestToken");
                request = newTransaction(items);
            }
        }
    }

    private static TransactWriteItemsRequest newTransaction(List<TransactWriteItem> items) {
        return TransactWriteItemsRequest.builder()
                .clientRequestToken(UUID.randomUUID().toString())
                .transactItems(items)
                .build();
    }

    private void backOff(int attempt, String message) {
        long delayMs = ThreadLocalRandom.current().nextLong(MIN_CONFLICT_BACKOFF_MS, MAX_CONFLICT_BACKOFF_MS + 1L);
        log.atWarn()
                .addKeyValue("attempt", attempt)
                .addKeyValue("retryInMs", delayMs)
                .log(message);
        sleeper.accept(delayMs);
    }

    private TransactWriteItem put(
            Map<String, AttributeValue> item,
            String condition,
            Map<String, String> names,
            Map<String, AttributeValue> values) {
        return TransactWriteItem.builder()
                .put(p -> {
                    p.tableName(table).item(item);
                    if (condition != null) {
                        p.conditionExpression(condition);
                    }
                    if (names != null && !names.isEmpty()) {
                        p.expressionAttributeNames(names);
                    }
                    if (values != null && !values.isEmpty()) {
                        p.expressionAttributeValues(values);
                    }
                })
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

    private static boolean hasReason(List<CancellationReason> reasons, String code) {
        return reasons != null && reasons.stream().anyMatch(reason -> code.equals(reason.code()));
    }

    private static boolean failed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && index >= 0
                && index < reasons.size()
                && CONDITIONAL_CHECK_FAILED.equals(reasons.get(index).code());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying DynamoDB transaction", e);
        }
    }
}
