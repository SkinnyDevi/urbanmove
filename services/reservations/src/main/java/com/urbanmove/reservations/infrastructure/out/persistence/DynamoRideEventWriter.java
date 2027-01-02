package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier.conditionFailed;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import com.urbanmove.reservations.infrastructure.out.persistence.item.RideItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionRetrier;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongConsumer;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/**
 * Adaptador DynamoDB que aplica los eventos de viaje (`TX-RIDE-STARTED` y `TX-RIDE-FINISHED`) una vez por `eventId`.
 *
 * <p>Un conflicto que sobrevive a los reintentos se propaga, para que SQS vuelva a entregar el mensaje.
 */
public final class DynamoRideEventWriter implements RideEventWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoRideEventWriter.class);
    private static final Duration RIDE_ENDED_TTL = Duration.ofDays(7);

    private final String table;
    private final TransactionItems items;
    private final TransactionRetrier transactions;

    public DynamoRideEventWriter(DynamoDbClient dynamo, String table, TransactionItems items) {
        this(dynamo, table, items, TransactionRetrier.DEFAULT_MAX_RETRIES, TransactionRetrier::sleep);
    }

    DynamoRideEventWriter(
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
    public RideStartedOutcome applyRideStarted(RideStartedPlan plan) {
        List<Step> steps = stepsOf(plan);
        try {
            transactions.execute(steps.stream().map(Step::item).toList());
            return new RideStartedOutcome.Applied();
        } catch (TransactionCanceledException e) {
            return firstFailure(steps, e).orElseThrow(() -> e);
        }
    }

    /** El orden fija la prioridad al traducir un fallo: evento duplicado, marcador de viaje y estado de los candados. */
    private List<Step> stepsOf(RideStartedPlan plan) {
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(
                items.insert(RideItems.processedEventItem(plan.eventId(), "RideStarted", plan.processedAt())),
                Optional.of(new RideStartedOutcome.Duplicate())));
        plan.activeRideWrite().ifPresent(write -> {
            var conflict = Optional.<RideStartedOutcome>of(new RideStartedOutcome.ActiveRideMarkerConflict());
            steps.add(new Step(putNewerRideMarker(write), conflict));
            steps.add(new Step(items.requireAbsent(ReservationsTable.rideEndedKey(write.rideId().value())), conflict));
        });
        plan.guardVehicleHoldAbsent().ifPresent(vehicleId ->
                steps.add(holdStep(items.requireAbsent(ReservationsTable.vehicleHoldKey(vehicleId.value())))));
        plan.effects().forEach(effect -> steps.addAll(stepsOf(effect)));
        return steps;
    }

    private List<Step> stepsOf(RideStartedEffect effect) {
        return switch (effect) {
            case RideStartedEffect.ConvertReservation(var converted, var version) -> closing(converted, version);
            case RideStartedEffect.CompensateReservation(var cancelled, var version, var event) ->
                    withOutbox(closing(cancelled, version), items.outbox(event));
            case RideStartedEffect.ExpireReservation(var expired, var version, var event) ->
                    withOutbox(closing(expired, version), items.outbox(event));
        };
    }

    private List<Step> closing(Reservation closed, long expectedVersion) {
        return List.of(
                holdStep(items.closeActive(closed, expectedVersion)),
                holdStep(items.releaseVehicleHold(closed)),
                holdStep(items.releaseUserHold(closed)));
    }

    private static List<Step> withOutbox(List<Step> closing, TransactWriteItem outbox) {
        List<Step> steps = new ArrayList<>(closing);
        steps.add(new Step(outbox, Optional.empty()));
        return steps;
    }

    private static Step holdStep(TransactWriteItem item) {
        return new Step(item, Optional.of(new RideStartedOutcome.HoldStateConflict()));
    }

    private static Optional<RideStartedOutcome> firstFailure(List<Step> steps, TransactionCanceledException failure) {
        return IntStream.range(0, steps.size())
                .filter(index -> conditionFailed(failure.cancellationReasons(), index))
                .mapToObj(index -> steps.get(index).onConditionFailed())
                .flatMap(Optional::stream)
                .findFirst();
    }

    /** Un `RideStarted` atrasado no pisa el marcador de un viaje que empezó después. */
    private TransactWriteItem putNewerRideMarker(RideStartedPlan.ActiveRideWrite write) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(RideItems.activeRideItem(write))
                        .conditionExpression("attribute_not_exists(" + PK + ") OR startedAt < :startedAt")
                        .expressionAttributeValues(
                                Map.of(":startedAt", s(ReservationsTable.timestamp(write.startedAt())))))
                .build();
    }

    @Override
    public RideFinishedOutcome applyRideFinished(
            UUID eventId, RideId rideId, VehicleId vehicleId, Instant finishedAt, Instant processedAt) {
        Instant tombstoneExpiresAt = processedAt.plus(RIDE_ENDED_TTL);
        TransactWriteItem processed =
                items.insert(RideItems.processedEventItem(eventId, "RideFinished", processedAt));
        TransactWriteItem tombstone = TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(RideItems.rideEndedItem(rideId, vehicleId, finishedAt, tombstoneExpiresAt)))
                .build();
        try {
            transactions.execute(List.of(processed, tombstone, deleteRideMarker(vehicleId, rideId)));
            return new RideFinishedOutcome.MarkerReleasedOrAbsent();
        } catch (TransactionCanceledException e) {
            if (conditionFailed(e.cancellationReasons(), 0)) {
                return new RideFinishedOutcome.Duplicate();
            }
            if (!conditionFailed(e.cancellationReasons(), 2)) {
                throw e;
            }
        }
        return finishKeepingMarker(processed, tombstone);
    }

    /** El marcador pertenece a otro viaje posterior: se escribe la lápida sin tocarlo. */
    private RideFinishedOutcome finishKeepingMarker(TransactWriteItem processed, TransactWriteItem tombstone) {
        try {
            transactions.execute(List.of(processed, tombstone));
            return new RideFinishedOutcome.MarkerOwnedByOtherRide();
        } catch (TransactionCanceledException e) {
            if (conditionFailed(e.cancellationReasons(), 0)) {
                return new RideFinishedOutcome.Duplicate();
            }
            throw e;
        }
    }

    private TransactWriteItem deleteRideMarker(VehicleId vehicleId, RideId rideId) {
        return TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(ReservationsTable.vehicleRideKey(vehicleId.value()))))
                        .conditionExpression("attribute_not_exists(" + PK + ") OR rideId = :rideId")
                        .expressionAttributeValues(Map.of(":rideId", s(rideId.value()))))
                .build();
    }

    /** Ítem de la transacción y qué significa que falle su condición; vacío si ningún resultado la explica. */
    private record Step(TransactWriteItem item, Optional<RideStartedOutcome> onConditionFailed) {}
}
