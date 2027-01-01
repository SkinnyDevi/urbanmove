package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.BROKEN_HOLDS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems.ACTIVE_VERSION_CONDITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier.hasConflict;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Adaptador DynamoDB que caduca reservas (`TX-EXP`) y aparta las que tienen los candados rotos. */
public final class DynamoExpirationWriter implements ExpirationWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoExpirationWriter.class);

    private final DynamoDbClient dynamo;
    private final String table;
    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoExpirationWriter(DynamoDbClient dynamo, String table, TransactionItems items) {
        this(dynamo, table, items, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep);
    }

    DynamoExpirationWriter(
            DynamoDbClient dynamo, String table, TransactionItems items, int maxTxConflictRetries, LongConsumer sleeper) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.items = Objects.requireNonNull(items, "items");
        this.transactions = new TransactionRetrier(
                dynamo, maxTxConflictRetries, Objects.requireNonNull(sleeper, "sleeper"), log);
    }

    @Override
    public ExpireOutcome expire(
            ExpiredReservation expired, long expectedVersion, List<EventDispatcher.OutgoingEvent> events) {
        return expire(expired, expectedVersion, events, transactions::execute);
    }

    @Override
    public ExpireOutcome expireForSweep(
            ExpiredReservation expired, long expectedVersion, List<EventDispatcher.OutgoingEvent> events) {
        try {
            return expire(
                    expired,
                    expectedVersion,
                    events,
                    transaction -> transactions.executeOnce(transaction, AwsClients.SWEEP_TX_TIMEOUT));
        } catch (ApiCallTimeoutException | ApiCallAttemptTimeoutException _) {
            log.atWarn()
                    .addKeyValue("reservationId", expired.reservationId().value())
                    .addKeyValue("timeoutMs", AwsClients.SWEEP_TX_TIMEOUT.toMillis())
                    .log("TX-EXP timed out during sweep; next tick will retry");
            return new ExpireOutcome.ConcurrentConflict();
        }
    }

    private ExpireOutcome expire(
            ExpiredReservation expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events,
            Consumer<List<TransactWriteItem>> execution) {
        // Los índices 0..2 son los que interpreta `expireFailure`; el outbox va detrás.
        List<TransactWriteItem> transaction = new ArrayList<>(List.of(
                items.closeActive(expired, expectedVersion),
                items.releaseVehicleHold(expired),
                items.releaseUserHold(expired)));
        events.forEach(event -> transaction.add(items.outbox(event)));

        try {
            execution.accept(transaction);
            return new ExpireOutcome.Expired();
        } catch (TransactionInProgressException _) {
            log.atWarn()
                    .addKeyValue("reservationId", expired.reservationId().value())
                    .log("TX-EXP hit TransactionInProgress");
            return new ExpireOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            return expireFailure(expired, e);
        }
    }

    /** Una condición fallida (estado 0 antes que candados 1 y 2) pesa más que un `TransactionConflict`. */
    private static ExpireOutcome expireFailure(ExpiredReservation expired, TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (conditionFailed(reasons, 0)) {
            log.atInfo()
                    .addKeyValue("reservationId", expired.reservationId().value())
                    .log("Reservation already closed or modified before TX-EXP");
            return new ExpireOutcome.AlreadyClosedOrModified();
        }
        if (conditionFailed(reasons, 1) || conditionFailed(reasons, 2)) {
            errorAbout(expired)
                    .log("Broken hold invariant detected during TX-EXP: active reservation hold points to another reservation");
            return new ExpireOutcome.BrokenHoldInvariant();
        }
        if (hasConflict(reasons)) {
            log.atWarn()
                    .addKeyValue("reservationId", expired.reservationId().value())
                    .log("TX-EXP hit TransactionConflict");
            return new ExpireOutcome.ConcurrentConflict();
        }
        throw failure;
    }

    @Override
    public void quarantineBrokenHold(ActiveReservation reservation) {
        try {
            dynamo.updateItem(moveToBrokenHolds(reservation));
            errorAbout(reservation)
                    .addKeyValue("quarantinePartition", BROKEN_HOLDS_PARTITION)
                    .log("Moved reservation with broken hold invariant to quarantine partition");
        } catch (ConditionalCheckFailedException _) {
            log.atInfo()
                    .addKeyValue("reservationId", reservation.reservationId().value())
                    .log("Reservation changed state before broken-hold quarantine update");
        } catch (SdkException e) {
            errorAbout(reservation)
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Failed to move broken-hold reservation to quarantine partition");
        }
    }

    private UpdateItemRequest moveToBrokenHolds(ActiveReservation reservation) {
        return UpdateItemRequest.builder()
                .tableName(table)
                .key(Map.of(PK, s(ReservationsTable.reservationKey(reservation.reservationId().value()))))
                .updateExpression("SET " + GSI1_PK + " = :broken")
                .conditionExpression(ACTIVE_VERSION_CONDITION)
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(
                        ":broken", s(BROKEN_HOLDS_PARTITION),
                        ":active", s("ACTIVE"),
                        ":expected", n(reservation.version())))
                .overrideConfiguration(c -> c.apiCallTimeout(AwsClients.SWEEP_QUARANTINE_TIMEOUT)
                        .apiCallAttemptTimeout(AwsClients.SWEEP_QUARANTINE_TIMEOUT))
                .build();
    }

    private static LoggingEventBuilder errorAbout(Reservation reservation) {
        return log.atError()
                .addKeyValue("reservationId", reservation.reservationId().value())
                .addKeyValue("vehicleId", reservation.vehicleId().value())
                .addKeyValue("userId", reservation.userId().value());
    }
}
