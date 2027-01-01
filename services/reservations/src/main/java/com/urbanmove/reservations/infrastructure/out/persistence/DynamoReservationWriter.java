package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.HOLD_EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems.ACTIVE_VERSION_CONDITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier.hasConflict;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.item.HoldItems;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier;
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
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Adaptador DynamoDB que crea y cancela reservas (`TX-CREATE` y `TX-CANCEL`) con candados, idempotencia y outbox. */
public final class DynamoReservationWriter implements ReservationWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoReservationWriter.class);

    private final String table;
    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoReservationWriter(DynamoDbClient dynamo, String table, TransactionItems items) {
        this(dynamo, table, items, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep);
    }

    DynamoReservationWriter(
            DynamoDbClient dynamo, String table, TransactionItems items, int maxTxConflictRetries, LongConsumer sleeper) {
        this.table = Objects.requireNonNull(table, "table");
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(
                Objects.requireNonNull(dynamo, "dynamo"),
                maxTxConflictRetries,
                Objects.requireNonNull(sleeper, "sleeper"),
                log);
    }

    @Override
    public CreateOutcome create(
            ActiveReservation reservation,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        // Los índices 0..4 son los que interpreta `createFailure`; el outbox va detrás.
        List<TransactWriteItem> transaction = new ArrayList<>(List.of(
                items.insert(ReservationItems.toItem(reservation)),
                items.insert(HoldItems.vehicleHoldItem(reservation)),
                items.insert(HoldItems.userHoldItem(reservation)),
                requireNoActiveRide(reservation.vehicleId(), now),
                items.idempotency(idempotencyKey, idempotencyRecord, now)));
        events.forEach(event -> transaction.add(items.outbox(event)));

        try {
            transactions.execute(transaction);
            return new CreateOutcome.Created();
        } catch (TransactionInProgressException _) {
            return new CreateOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            return createFailure(e);
        }
    }

    @Override
    public CancelOutcome cancel(
            CancelledReservation cancelled,
            long expectedVersion,
            Instant now,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events) {
        // Los índices 0..3 son los que interpreta `cancelFailure`; el outbox va detrás.
        List<TransactWriteItem> transaction = new ArrayList<>(List.of(
                cancelUnexpired(cancelled, expectedVersion, now),
                items.releaseVehicleHold(cancelled),
                items.releaseUserHold(cancelled),
                items.idempotency(idempotencyKey, idempotencyRecord, now)));
        events.forEach(event -> transaction.add(items.outbox(event)));

        try {
            transactions.execute(transaction);
            return new CancelOutcome.Cancelled();
        } catch (TransactionInProgressException _) {
            return new CancelOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            return cancelFailure(e);
        }
    }

    /** Ignora los marcadores cuyo TTL ya venció: DynamoDB puede tardar horas en borrarlos. */
    private TransactWriteItem requireNoActiveRide(VehicleId vehicleId, Instant now) {
        return TransactWriteItem.builder()
                .conditionCheck(c -> c.tableName(table)
                        .key(Map.of(PK, s(ReservationsTable.vehicleRideKey(vehicleId.value()))))
                        .conditionExpression("attribute_not_exists(" + PK + ") OR " + EXPIRES_AT + " < :nowEpoch")
                        .expressionAttributeValues(Map.of(":nowEpoch", n(now.getEpochSecond()))))
                .build();
    }

    /** Una reserva ya vencida no se cancela aunque siga guardada como `ACTIVE`. */
    private TransactWriteItem cancelUnexpired(CancelledReservation cancelled, long expectedVersion, Instant now) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(ReservationItems.toItem(cancelled))
                        .conditionExpression(ACTIVE_VERSION_CONDITION + " AND " + HOLD_EXPIRES_AT + " > :now")
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(
                                ":active", s("ACTIVE"),
                                ":expected", n(expectedVersion),
                                ":now", s(ReservationsTable.timestamp(now)))))
                .build();
    }

    /** Una condición fallida (idempotencia 4, viaje 3, vehículo 1, usuario 2) pesa más que un `TransactionConflict`. */
    private static CreateOutcome createFailure(TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (conditionFailed(reasons, 4)) {
            return new CreateOutcome.IdempotencyKeyConflict();
        }
        if (conditionFailed(reasons, 3)) {
            return new CreateOutcome.VehicleInUseConflict();
        }
        if (conditionFailed(reasons, 1)) {
            return new CreateOutcome.VehicleHoldConflict();
        }
        if (conditionFailed(reasons, 2)) {
            return new CreateOutcome.UserHoldConflict();
        }
        if (hasConflict(reasons)) {
            return new CreateOutcome.ConcurrentConflict();
        }
        throw failure;
    }

    /** Una condición fallida (idempotencia 3, luego estado 0 y candados 1 y 2) pesa más que un `TransactionConflict`. */
    private static CancelOutcome cancelFailure(TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (conditionFailed(reasons, 3)) {
            return new CancelOutcome.IdempotencyKeyConflict();
        }
        if (conditionFailed(reasons, 0) || conditionFailed(reasons, 1) || conditionFailed(reasons, 2)) {
            return new CancelOutcome.StateOrVersionConflict();
        }
        if (hasConflict(reasons)) {
            return new CancelOutcome.ConcurrentConflict();
        }
        throw failure;
    }
}
