package com.urbanmove.reservations.architecture.usecases.reservation.cancel;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.usecases.IdempotencyCheck;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import com.urbanmove.reservations.architecture.usecases.OutgoingEvents;
import com.urbanmove.reservations.architecture.usecases.reservation.InlineExpiration;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: cancelar una reserva activa con idempotencia, expiración en línea y relectura consistente. */
public final class CancelReservationUseCase implements CancelReservation {

    public static final String OPERATION = "CANCEL_RESERVATION";

    private final ReservationReader reader;
    private final CancellationReplay replay;
    private final CancellationRefusal refusal;
    private final CancellationRecorder recorder;
    private final Supplier<UUID> eventIds;
    private final Clock clock;

    public CancelReservationUseCase(
            ReservationReader reader,
            ReservationWriter writer,
            ExpirationWriter expirationWriter,
            IdempotencyStore idempotencyStore,
            EventDispatcher events,
            Supplier<UUID> eventIds,
            Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.eventIds = Objects.requireNonNull(eventIds, "eventIds");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.refusal = new CancellationRefusal(
                reader,
                new InlineExpiration(
                        reader,
                        Objects.requireNonNull(expirationWriter, "expirationWriter"),
                        Objects.requireNonNull(events, "events"),
                        eventIds),
                clock);
        this.replay = new CancellationReplay(new IdempotencyCheck(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"), reader, clock));
        this.recorder = new CancellationRecorder(
                replay, refusal, Objects.requireNonNull(writer, "writer"), events);
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human && human.hasRole(Role.USER))) {
            return new Result.Forbidden();
        }
        IdempotentRequest request = IdempotentRequest.of(
                command.idempotencyKey(),
                OPERATION,
                human.userId().value(),
                command.reservationId().value(),
                command.reason().map(CancellationReason::value).orElse(""));
        return replay.of(request).orElseGet(() -> cancelNew(human.userId(), command, request));
    }

    private Result cancelNew(UserId userId, Command command, IdempotentRequest request) {
        return switch (reader.findById(command.reservationId())) {
            case Lookup.NotFound<Reservation> _ -> new Result.NotFound();
            case Lookup.Found<Reservation>(var reservation) when !reservation.userId().equals(userId) ->
                    new Result.Forbidden();
            case Lookup.Found<Reservation>(ActiveReservation active) -> cancelActive(active, command, request);
            case Lookup.Found<Reservation>(var closed) -> refusal.ofClosed(closed, command.reason());
        };
    }

    private Result cancelActive(ActiveReservation active, Command command, IdempotentRequest request) {
        Instant now = clock.instant();
        return switch (active.cancel(command.reason(), now)) {
            case TransitionResult.Rejected<ReservationChange<CancelledReservation>, Reservation.Action> _ ->
                    refusal.ofExpired(active, command.reason(), now);
            case TransitionResult.Transitioned<ReservationChange<CancelledReservation>, Reservation.Action>(
                    var change) -> {
                var outgoing = OutgoingEvents.wrap(change.events(), command.correlationId(), eventIds);
                yield recorder.record(change.reservation(), active.version(), request, outgoing, now);
            }
        };
    }
}
