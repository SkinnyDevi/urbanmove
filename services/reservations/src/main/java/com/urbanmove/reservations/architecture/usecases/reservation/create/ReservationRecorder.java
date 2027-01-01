package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.usecases.IdempotencyCheck;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import com.urbanmove.reservations.architecture.usecases.OutgoingEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Guarda la reserva nueva, publica sus eventos y explica por qué no se pudo guardar. */
final class ReservationRecorder {

    private final IdempotencyCheck idempotency;
    private final HeldLocks locks;
    private final ReservationWriter writer;
    private final EventDispatcher events;
    private final Supplier<UUID> eventIds;
    private final Clock clock;
    private final Duration ttl;

    ReservationRecorder(
            IdempotencyCheck idempotency,
            HeldLocks locks,
            ReservationWriter writer,
            EventDispatcher events,
            Supplier<UUID> eventIds,
            Clock clock,
            Duration ttl) {
        this.idempotency = idempotency;
        this.locks = locks;
        this.writer = writer;
        this.events = events;
        this.eventIds = eventIds;
        this.clock = clock;
        this.ttl = ttl;
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    Optional<CreateReservation.Result> replayOf(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New _ -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(var reservation) ->
                    Optional.of(new CreateReservation.Result.Replayed(reservation));
            case IdempotencyCheck.Verdict.KeyReused _ ->
                    Optional.of(new CreateReservation.Result.IdempotencyKeyReused());
        };
    }

    /** Repite una sola vez, y solo si el candado que chocó ya no estaba o había vencido. */
    CreateReservation.Result record(ReservationDraft draft, IdempotentRequest request) {
        return attempt(draft, request)
                .or(() -> attempt(draft, request))
                .orElseGet(CreateReservation.Result.ConcurrentConflict::new);
    }

    /** Vacío si se puede repetir. */
    private Optional<CreateReservation.Result> attempt(ReservationDraft draft, IdempotentRequest request) {
        Instant now = clock.instant();
        ReservationChange<ActiveReservation> change = ActiveReservation.create(draft.startingAt(now, ttl));
        var outgoing = OutgoingEvents.wrap(change.events(), draft.correlationId(), eventIds);
        var idempotencyRecord = request.recordFor(draft.reservationId());
        return switch (writer.create(change.reservation(), request.key(), idempotencyRecord, outgoing, now)) {
            case ReservationWriter.CreateOutcome.Created _ -> Optional.of(created(change.reservation(), outgoing));
            case ReservationWriter.CreateOutcome.IdempotencyKeyConflict _ ->
                    Optional.of(replayOf(request).orElseGet(CreateReservation.Result.IdempotencyKeyReused::new));
            case ReservationWriter.CreateOutcome.VehicleInUseConflict _ ->
                    Optional.of(HeldLocks.notAvailable(draft.vehicleId(), VehicleState.IN_USE));
            case ReservationWriter.CreateOutcome.VehicleHoldConflict _ ->
                    locks.blockingVehicleHold(draft.vehicleId(), clock.instant());
            case ReservationWriter.CreateOutcome.UserHoldConflict _ ->
                    locks.blockingUserHold(draft.userId(), clock.instant());
            case ReservationWriter.CreateOutcome.ConcurrentConflict _ -> Optional.of(explainConflict(draft, request));
        };
    }

    private CreateReservation.Result created(
            ActiveReservation reservation, List<EventDispatcher.OutgoingEvent> outgoing) {
        events.dispatch(outgoing);
        return new CreateReservation.Result.Created(reservation);
    }

    /** Relee clave y candados, en el orden de prioridad de la transacción, antes de responder conflicto. */
    private CreateReservation.Result explainConflict(ReservationDraft draft, IdempotentRequest request) {
        return replayOf(request).orElseGet(() -> blockingLock(draft, clock.instant()));
    }

    private CreateReservation.Result blockingLock(ReservationDraft draft, Instant now) {
        return locks.blockingRide(draft.vehicleId(), now)
                .or(() -> locks.blockingVehicleHold(draft.vehicleId(), now))
                .or(() -> locks.blockingUserHold(draft.userId(), now))
                .orElseGet(CreateReservation.Result.ConcurrentConflict::new);
    }
}
