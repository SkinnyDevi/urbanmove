package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationItems.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationItems.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.BROKEN_HOLDS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.HOLD_EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.OUTBOX_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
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
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.IdempotentParameterMismatchException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Adaptador DynamoDB transaccional de `reservations` (`TX-CREATE`, `TX-CANCEL`, `TX-EXP`, `TX-RIDE-*`). */
public final class DynamoReservationWriter implements ReservationWriter, ExpirationWriter, RideEventWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoReservationWriter.class);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final Duration RIDE_ENDED_TTL = Duration.ofDays(7);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final String TRANSACTION_CONFLICT = "TransactionConflict";
    private static final int DEFAULT_MAX_TX_CONFLICT_RETRIES = 3;
    private static final long MIN_CONFLICT_BACKOFF_MS = 20L;
    private static final long MAX_CONFLICT_BACKOFF_MS = 100L;
    private static final String ACTIVE_VERSION_CONDITION =
            "attribute_exists(" + PK + ") AND #status = :active AND version = :expected";
    private static final String HOLD_DELETE_CONDITION =
            "attribute_not_exists(" + PK + ") OR reservationId = :resId";

    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;
    private final int maxTxConflictRetries;
    private final LongConsumer sleeper;

    public DynamoReservationWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes) {
        this(dynamo, table, envelopes, DEFAULT_MAX_TX_CONFLICT_RETRIES, DynamoReservationWriter::sleep);
    }

    DynamoReservationWriter(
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
    public CreateOutcome create(
            ActiveReservation reservation,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        List<TransactWriteItem> items = new ArrayList<>(6);
        // Índice 0: RESERVATION#
        items.add(put(ReservationItems.toItem(reservation), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 1: VEHICLE#<vehId>#HOLD
        items.add(put(ReservationItems.vehicleHoldItem(reservation), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 2: USER#<usrId>#HOLD
        items.add(put(ReservationItems.userHoldItem(reservation), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 3: ConditionCheck VEHICLE#<vehId>#RIDE (ignora marcadores cuyo TTL startedAt+24h ya venció, N5)
        items.add(conditionCheck(
                ReservationsTable.vehicleRideKey(reservation.vehicleId().value()),
                "attribute_not_exists(" + PK + ") OR " + EXPIRES_AT + " < :nowEpoch",
                null,
                Map.of(":nowEpoch", n(now.getEpochSecond()))));
        // Índice 4: IDEMPOTENCY#<key> (TTL 24 h)
        items.add(put(
                idempotencyItem(idempotencyKey, idempotencyRecord, now),
                "attribute_not_exists(" + PK + ")",
                null,
                null));
        // Índice 5: OUTBOX#<eventId>
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), "attribute_not_exists(" + PK + ")", null, null));
        }

        try {
            executeTransaction(items);
            return new CreateOutcome.Created();
        } catch (TransactionInProgressException e) {
            return new CreateOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Orden estricto de prioridad §1.5: cualquier ConditionalCheckFailed (4 -> 3 -> 1 -> 2) antes que TransactionConflict
            if (failed(reasons, 4)) {
                return new CreateOutcome.IdempotencyKeyConflict();
            }
            if (failed(reasons, 3)) {
                return new CreateOutcome.VehicleInUseConflict();
            }
            if (failed(reasons, 1)) {
                return new CreateOutcome.VehicleHoldConflict();
            }
            if (failed(reasons, 2)) {
                return new CreateOutcome.UserHoldConflict();
            }
            if (hasTransactionConflict(reasons)) {
                return new CreateOutcome.ConcurrentConflict();
            }
            throw e;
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
        List<TransactWriteItem> items = new ArrayList<>(5);
        // Índice 0: RESERVATION# (ACTIVE -> CANCELLED con guarda holdExpiresAt > :now)
        items.add(put(
                ReservationItems.toItem(cancelled),
                ACTIVE_VERSION_CONDITION + " AND " + HOLD_EXPIRES_AT + " > :now",
                Map.of("#status", "status"),
                Map.of(
                        ":active", s("ACTIVE"),
                        ":expected", n(expectedVersion),
                        ":now", s(ReservationsTable.timestamp(now)))));
        // Índice 1: Delete VEHICLE#<vehId>#HOLD condicionado (P1)
        items.add(deleteHold(
                ReservationsTable.vehicleHoldKey(cancelled.vehicleId().value()),
                cancelled.reservationId().value()));
        // Índice 2: Delete USER#<usrId>#HOLD condicionado (P1)
        items.add(deleteHold(
                ReservationsTable.userHoldKey(cancelled.userId().value()),
                cancelled.reservationId().value()));
        // Índice 3: IDEMPOTENCY#<key>
        items.add(put(
                idempotencyItem(idempotencyKey, idempotencyRecord, now),
                "attribute_not_exists(" + PK + ")",
                null,
                null));
        // Índice 4: OUTBOX#<eventId>
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), "attribute_not_exists(" + PK + ")", null, null));
        }

        try {
            executeTransaction(items);
            return new CancelOutcome.Cancelled();
        } catch (TransactionInProgressException e) {
            return new CancelOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Prioridad §1.5: cualquier ConditionalCheckFailed (índice 3 antes que 0/1/2) antes que TransactionConflict
            if (failed(reasons, 3)) {
                return new CancelOutcome.IdempotencyKeyConflict();
            }
            if (failed(reasons, 0) || failed(reasons, 1) || failed(reasons, 2)) {
                return new CancelOutcome.StateOrVersionConflict();
            }
            if (hasTransactionConflict(reasons)) {
                return new CancelOutcome.ConcurrentConflict();
            }
            throw e;
        }
    }

    @Override
    public ExpireOutcome expire(
            ExpiredReservation expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events) {
        return expireInternal(expired, expectedVersion, events, maxTxConflictRetries, null);
    }

    @Override
    public ExpireOutcome expireForSweep(
            ExpiredReservation expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events) {
        return expireInternal(expired, expectedVersion, events, 0, AwsClients.SWEEP_TX_TIMEOUT);
    }

    @Override
    public void quarantineBrokenHold(ActiveReservation reservation) {
        UpdateItemRequest request = UpdateItemRequest.builder()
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
        try {
            dynamo.updateItem(request);
            log.atError()
                    .addKeyValue("reservationId", reservation.reservationId().value())
                    .addKeyValue("vehicleId", reservation.vehicleId().value())
                    .addKeyValue("userId", reservation.userId().value())
                    .addKeyValue("quarantinePartition", BROKEN_HOLDS_PARTITION)
                    .log("Moved reservation with broken hold invariant to quarantine partition");
        } catch (ConditionalCheckFailedException _) {
            log.atInfo()
                    .addKeyValue("reservationId", reservation.reservationId().value())
                    .log("Reservation changed state before broken-hold quarantine update");
        } catch (SdkException e) {
            log.atError()
                    .addKeyValue("reservationId", reservation.reservationId().value())
                    .addKeyValue("vehicleId", reservation.vehicleId().value())
                    .addKeyValue("userId", reservation.userId().value())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Failed to move broken-hold reservation to quarantine partition");
        }
    }

    private ExpireOutcome expireInternal(
            ExpiredReservation expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events,
            int conflictRetries,
            Duration callTimeout) {
        List<TransactWriteItem> items = new ArrayList<>(4);
        // Índice 0: RESERVATION# (ACTIVE -> EXPIRED, retira gsi1)
        items.add(put(
                ReservationItems.toItem(expired),
                ACTIVE_VERSION_CONDITION,
                Map.of("#status", "status"),
                Map.of(":active", s("ACTIVE"), ":expected", n(expectedVersion))));
        // Índice 1: Delete VEHICLE#<vehId>#HOLD condicionado (P1)
        items.add(deleteHold(
                ReservationsTable.vehicleHoldKey(expired.vehicleId().value()),
                expired.reservationId().value()));
        // Índice 2: Delete USER#<usrId>#HOLD condicionado (P1)
        items.add(deleteHold(
                ReservationsTable.userHoldKey(expired.userId().value()),
                expired.reservationId().value()));
        // Índice 3: OUTBOX#<eventId>
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), "attribute_not_exists(" + PK + ")", null, null));
        }

        try {
            executeTransaction(items, conflictRetries, callTimeout);
            return new ExpireOutcome.Expired();
        } catch (ApiCallTimeoutException | ApiCallAttemptTimeoutException e) {
            if (callTimeout != null) {
                log.atWarn()
                        .addKeyValue("reservationId", expired.reservationId().value())
                        .addKeyValue("timeoutMs", callTimeout.toMillis())
                        .log("TX-EXP timed out during sweep; next tick will retry");
                return new ExpireOutcome.ConcurrentConflict();
            }
            throw e;
        } catch (TransactionInProgressException e) {
            log.atWarn()
                    .addKeyValue("reservationId", expired.reservationId().value())
                    .log("TX-EXP hit TransactionInProgress");
            return new ExpireOutcome.ConcurrentConflict();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Prioridad §1.5: cualquier ConditionalCheckFailed (0 antes que 1/2) antes que TransactionConflict
            if (failed(reasons, 0)) {
                log.atInfo()
                        .addKeyValue("reservationId", expired.reservationId().value())
                        .log("Reservation already closed or modified before TX-EXP");
                return new ExpireOutcome.AlreadyClosedOrModified();
            }
            if (failed(reasons, 1) || failed(reasons, 2)) {
                log.atError()
                        .addKeyValue("reservationId", expired.reservationId().value())
                        .addKeyValue("vehicleId", expired.vehicleId().value())
                        .addKeyValue("userId", expired.userId().value())
                        .log("Broken hold invariant detected during TX-EXP: active reservation hold points to another reservation");
                return new ExpireOutcome.BrokenHoldInvariant();
            }
            if (hasTransactionConflict(reasons)) {
                log.atWarn()
                        .addKeyValue("reservationId", expired.reservationId().value())
                        .log("TX-EXP hit TransactionConflict");
                return new ExpireOutcome.ConcurrentConflict();
            }
            throw e;
        }
    }

    @Override
    public RideEventWriter.RideStartedOutcome applyRideStarted(RideStartedPlan plan) {
        List<TransactWriteItem> items = new ArrayList<>(11);
        int rideMarkerIndex = -1;
        int rideEndedCheckIndex = -1;
        List<Integer> holdStateIndices = new ArrayList<>();

        // Índice 0 fijo: R1 PROCESSED#<eventId>
        items.add(put(
                ReservationItems.processedEventItem(plan.eventId(), "RideStarted", plan.processedAt()),
                "attribute_not_exists(" + PK + ")",
                null,
                null));

        // R2: marcador VEHICLE#<vehId>#RIDE + ConditionCheck sin RIDE_ENDED#<rideId>
        if (plan.activeRideWrite().isPresent()) {
            RideStartedPlan.ActiveRideWrite write = plan.activeRideWrite().get();
            rideMarkerIndex = items.size();
            items.add(put(
                    ReservationItems.activeRideItem(write),
                    "attribute_not_exists(" + PK + ") OR startedAt < :startedAt",
                    null,
                    Map.of(":startedAt", s(ReservationsTable.timestamp(write.startedAt())))));
            rideEndedCheckIndex = items.size();
            items.add(conditionCheck(
                    ReservationsTable.rideEndedKey(write.rideId().value()),
                    "attribute_not_exists(" + PK + ")",
                    null,
                    null));
        }

        // Guarda A1: ConditionCheck attribute_not_exists(VEHICLE#<vehId>#HOLD)
        if (plan.guardVehicleHoldAbsent().isPresent()) {
            holdStateIndices.add(items.size());
            items.add(conditionCheck(
                    ReservationsTable.vehicleHoldKey(plan.guardVehicleHoldAbsent().get().value()),
                    "attribute_not_exists(" + PK + ")",
                    null,
                    null));
        }

        // Efectos de R3a / R3b / R4
        for (RideStartedEffect effect : plan.effects()) {
            switch (effect) {
                case RideStartedEffect.ConvertReservation c -> {
                    holdStateIndices.add(items.size());
                    items.add(putActiveTransition(c.converted(), c.expectedVersion()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.vehicleHoldKey(c.converted().vehicleId().value()),
                            c.converted().reservationId().value()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.userHoldKey(c.converted().userId().value()),
                            c.converted().reservationId().value()));
                }
                case RideStartedEffect.CompensateReservation c -> {
                    holdStateIndices.add(items.size());
                    items.add(putActiveTransition(c.cancelled(), c.expectedVersion()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.vehicleHoldKey(c.cancelled().vehicleId().value()),
                            c.cancelled().reservationId().value()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.userHoldKey(c.cancelled().userId().value()),
                            c.cancelled().reservationId().value()));
                    items.add(put(outboxItem(c.event()), "attribute_not_exists(" + PK + ")", null, null));
                }
                case RideStartedEffect.ExpireReservation e -> {
                    holdStateIndices.add(items.size());
                    items.add(putActiveTransition(e.expired(), e.expectedVersion()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.vehicleHoldKey(e.expired().vehicleId().value()),
                            e.expired().reservationId().value()));
                    holdStateIndices.add(items.size());
                    items.add(deleteHold(
                            ReservationsTable.userHoldKey(e.expired().userId().value()),
                            e.expired().reservationId().value()));
                    items.add(put(outboxItem(e.event()), "attribute_not_exists(" + PK + ")", null, null));
                }
            }
        }

        try {
            executeTransaction(items);
            return new RideEventWriter.RideStartedOutcome.Applied();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0)) {
                return new RideEventWriter.RideStartedOutcome.Duplicate();
            }
            if ((rideMarkerIndex >= 0 && failed(reasons, rideMarkerIndex))
                    || (rideEndedCheckIndex >= 0 && failed(reasons, rideEndedCheckIndex))) {
                return new RideEventWriter.RideStartedOutcome.ActiveRideMarkerConflict();
            }
            for (int index : holdStateIndices) {
                if (failed(reasons, index)) {
                    return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
                }
            }
            if (hasTransactionConflict(reasons)) {
                // Propaga SdkException tras agotar reintentos para que SQS reintente sin ACK (§1.5).
                throw e;
            }
            throw e;
        }
    }

    @Override
    public RideEventWriter.RideFinishedOutcome applyRideFinished(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            Instant finishedAt,
            Instant processedAt) {
        Instant tombstoneExpiresAt = processedAt.plus(RIDE_ENDED_TTL);
        TransactWriteItem putProcessed = put(
                ReservationItems.processedEventItem(eventId, "RideFinished", processedAt),
                "attribute_not_exists(" + PK + ")",
                null,
                null);
        TransactWriteItem putRideEnded = put(
                ReservationItems.rideEndedItem(rideId, vehicleId, finishedAt, tombstoneExpiresAt),
                null,
                null,
                null);
        TransactWriteItem deleteRideMarker = TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(ReservationsTable.vehicleRideKey(vehicleId.value()))))
                        .conditionExpression("attribute_not_exists(" + PK + ") OR rideId = :rideId")
                        .expressionAttributeValues(Map.of(":rideId", s(rideId.value()))))
                .build();

        // TX-RIDE-FINISHED-FULL (3 ítems)
        try {
            executeTransaction(List.of(putProcessed, putRideEnded, deleteRideMarker));
            return new RideEventWriter.RideFinishedOutcome.MarkerReleasedOrAbsent();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0)) {
                return new RideEventWriter.RideFinishedOutcome.Duplicate();
            }
            if (!failed(reasons, 2)) {
                throw e;
            }
        }

        // Respaldo TX-RIDE-FINISHED-TOMBSTONE (el marcador pertenece a otro viaje posterior)
        try {
            executeTransaction(List.of(putProcessed, putRideEnded));
            return new RideEventWriter.RideFinishedOutcome.MarkerOwnedByOtherRide();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0)) {
                return new RideEventWriter.RideFinishedOutcome.Duplicate();
            }
            throw e;
        }
    }

    private TransactWriteItem putActiveTransition(Reservation next, long expectedVersion) {
        return put(
                ReservationItems.toItem(next),
                ACTIVE_VERSION_CONDITION,
                Map.of("#status", "status"),
                Map.of(":active", s("ACTIVE"), ":expected", n(expectedVersion)));
    }

    private TransactWriteItem deleteHold(String holdPk, String reservationId) {
        return TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(holdPk)))
                        .conditionExpression(HOLD_DELETE_CONDITION)
                        .expressionAttributeValues(Map.of(":resId", s(reservationId))))
                .build();
    }

    private Map<String, AttributeValue> idempotencyItem(
            UUID idempotencyKey, IdempotencyStore.IdempotencyRecord record, Instant now) {
        long expiresAt = now.plus(IDEMPOTENCY_TTL).getEpochSecond();
        return Map.of(
                PK, s(ReservationsTable.idempotencyKey(idempotencyKey.toString())),
                "operation", s(record.operation()),
                "fingerprint", s(record.fingerprint()),
                "resourceId", s(record.resourceId().value()),
                EXPIRES_AT, n(expiresAt));
    }

    private Map<String, AttributeValue> outboxItem(EventDispatcher.OutgoingEvent event) {
        String occurredAt = EventEnvelopes.timestamp(event.event().occurredAt());
        return Map.of(
                PK, s(ReservationsTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(OUTBOX_PARTITION),
                GSI1_SK, s(occurredAt + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(EventEnvelopes.eventType(event.event())),
                "correlationId", s(event.correlationId().toString()),
                "envelope", s(envelopes.toJson(event)));
    }

    private TransactWriteItem put(
            Map<String, AttributeValue> item,
            String condition,
            Map<String, String> names,
            Map<String, AttributeValue> values) {
        return TransactWriteItem.builder().put(p -> {
            p.tableName(table).item(item);
            if (condition != null) {
                p.conditionExpression(condition);
            }
            if (names != null) {
                p.expressionAttributeNames(names);
            }
            if (values != null) {
                p.expressionAttributeValues(values);
            }
        }).build();
    }

    private TransactWriteItem conditionCheck(
            String pk, String condition, Map<String, String> names, Map<String, AttributeValue> values) {
        return TransactWriteItem.builder().conditionCheck(c -> {
            c.tableName(table).key(Map.of(PK, s(pk))).conditionExpression(condition);
            if (names != null) {
                c.expressionAttributeNames(names);
            }
            if (values != null) {
                c.expressionAttributeValues(values);
            }
        }).build();
    }

    private void executeTransaction(List<TransactWriteItem> items) {
        executeTransaction(items, maxTxConflictRetries, null);
    }

    private void executeTransaction(List<TransactWriteItem> items, int conflictRetries, Duration callTimeout) {
        TransactWriteItemsRequest request = buildTransactionRequest(items, UUID.randomUUID().toString(), callTimeout);
        for (int attempt = 0; ; attempt++) {
            try {
                dynamo.transactWriteItems(request);
                return;
            } catch (IdempotentParameterMismatchException e) {
                log.atError()
                        .addKeyValue("attempt", attempt + 1)
                        .addKeyValue("reason", e.getMessage())
                        .log("DynamoDB IdempotentParameterMismatchException");
                throw e;
            } catch (TransactionInProgressException e) {
                if (attempt < conflictRetries) {
                    long backoffMs = randomConflictBackoffMs();
                    log.atWarn()
                            .addKeyValue("attempt", attempt + 1)
                            .addKeyValue("retryInMs", backoffMs)
                            .log("DynamoDB transaction in progress, retrying with same clientRequestToken");
                    sleeper.accept(backoffMs);
                    continue;
                }
                throw e;
            } catch (TransactionCanceledException e) {
                if (hasTransactionConflict(e.cancellationReasons())
                        && !hasConditionalCheckFailed(e.cancellationReasons())
                        && attempt < conflictRetries) {
                    long backoffMs = randomConflictBackoffMs();
                    log.atWarn()
                            .addKeyValue("attempt", attempt + 1)
                            .addKeyValue("retryInMs", backoffMs)
                            .log("DynamoDB transaction conflict, retrying with new clientRequestToken");
                    sleeper.accept(backoffMs);
                    request = buildTransactionRequest(items, UUID.randomUUID().toString(), callTimeout);
                    continue;
                }
                throw e;
            }
        }
    }

    private static TransactWriteItemsRequest buildTransactionRequest(
            List<TransactWriteItem> items, String clientRequestToken, Duration callTimeout) {
        TransactWriteItemsRequest.Builder builder = TransactWriteItemsRequest.builder()
                .clientRequestToken(clientRequestToken)
                .transactItems(items);
        if (callTimeout != null) {
            builder.overrideConfiguration(c -> c.apiCallTimeout(callTimeout)
                    .apiCallAttemptTimeout(callTimeout));
        }
        return builder.build();
    }

    private static long randomConflictBackoffMs() {
        return ThreadLocalRandom.current()
                .nextLong(MIN_CONFLICT_BACKOFF_MS, MAX_CONFLICT_BACKOFF_MS + 1);
    }

    private static boolean hasTransactionConflict(List<CancellationReason> reasons) {
        return reasons != null
                && reasons.stream().anyMatch(reason -> TRANSACTION_CONFLICT.equals(reason.code()));
    }

    private static boolean hasConditionalCheckFailed(List<CancellationReason> reasons) {
        return reasons != null
                && reasons.stream().anyMatch(reason -> CONDITIONAL_CHECK_FAILED.equals(reason.code()));
    }

    private static boolean failed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && reasons.size() > index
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
