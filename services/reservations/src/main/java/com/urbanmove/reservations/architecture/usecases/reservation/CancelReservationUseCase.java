package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: cancelar una reserva activa con idempotencia, expiración en línea y relectura consistente. */
public final class CancelReservationUseCase implements CancelReservation {

    public static final String OPERATION = "CANCEL_RESERVATION";

    private final ReservationReader reservationReader;
    private final ReservationWriter reservationWriter;
    private final IdempotencyStore idempotencyStore;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public CancelReservationUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            IdempotencyStore idempotencyStore,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human && human.hasRole(Role.USER))) {
            return new Result.Forbidden();
        }
        UserId userId = human.userId();
        String fingerprint = fingerprint(userId, command.reservationId().value(), command.reason());

        // 1. Comprobación previa y consistente de IDEMPOTENCY#
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveExistingIdempotency(existing, fingerprint);
        }

        // 2. Lectura consistente y pertenencia antes del estado
        Reservation reservation;
        switch (reservationReader.findById(command.reservationId())) {
            case Lookup.NotFound<Reservation> ignored -> {
                return new Result.NotFound();
            }
            case Lookup.Found<Reservation>(Reservation found) -> reservation = found;
        }

        if (!reservation.userId().equals(userId)) {
            return new Result.Forbidden();
        }

        Instant now = clock.instant();
        if (!(reservation instanceof Reservation.Active active)) {
            return rejectNonActive(reservation, command.reason(), now);
        }

        // 3. Si venció (holdExpiresAt <= now), expira en línea con TX-EXP y devuelve 409 EXPIRED
        if (active.isExpiredAt(now)) {
            return expireInlineAndReject(active, command.reason(), now);
        }

        // 4. TX-CANCEL con guarda holdExpiresAt > :now y bloqueo optimista
        TransitionResult<Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action> transition =
                active.cancel(command.reason(), now);
        Reservation.Transitioned<Reservation.Cancelled> transitioned = switch (transition) {
            case TransitionResult.Transitioned<
                    Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action>(var t) -> t;
            case TransitionResult.Rejected<
                    Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action>(var action, var reason) -> {
                yield null;
            }
        };
        if (transitioned == null) {
            return rejectNonActive(active, command.reason(), now);
        }

        List<EventDispatcher.OutgoingEvent> outgoing = transitioned.events().stream()
                .map(event -> new EventDispatcher.OutgoingEvent(
                        eventIdGenerator.get(), command.correlationId(), event))
                .toList();
        IdempotencyStore.IdempotencyRecord idempotencyRecord =
                new IdempotencyStore.IdempotencyRecord(OPERATION, fingerprint, active.reservationId());

        return switch (reservationWriter.cancel(
                transitioned.reservation(),
                active.version(),
                now,
                command.idempotencyKey(),
                idempotencyRecord,
                outgoing)) {
            case ReservationWriter.CancelOutcome.Cancelled ignored -> {
                eventDispatcher.dispatch(outgoing);
                yield new Result.Cancelled(transitioned.reservation());
            }
            case ReservationWriter.CancelOutcome.IdempotencyKeyConflict ignored ->
                    resolveIdempotencyConflict(command.idempotencyKey(), fingerprint);
            case ReservationWriter.CancelOutcome.StateOrVersionConflict ignored ->
                    resolveAfterConflict(active, command.reason());
            case ReservationWriter.CancelOutcome.ConcurrentConflict ignored ->
                    new Result.ConcurrentConflict();
        };
    }

    private Result expireInlineAndReject(
            Reservation.Active active, Optional<CancellationReason> reason, Instant now) {
        if (active.expire()
                instanceof TransitionResult.Transitioned<
                        Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var transitioned)) {
            List<EventDispatcher.OutgoingEvent> outgoing = transitioned.events().stream()
                    .map(event -> new EventDispatcher.OutgoingEvent(
                            eventIdGenerator.get(), active.originCorrelationId(), event))
                    .toList();
            if (reservationWriter.expire(transitioned.reservation(), active.version(), outgoing)
                    instanceof ReservationWriter.ExpireOutcome.Expired) {
                eventDispatcher.dispatch(outgoing);
                return rejectNonActive(transitioned.reservation(), reason, now);
            }
        }
        return switch (reservationReader.findById(active.reservationId())) {
            case Lookup.Found<Reservation>(Reservation reloaded) -> {
                if (reloaded instanceof Reservation.Active) {
                    yield new Result.ConcurrentConflict();
                }
                yield rejectNonActive(reloaded, reason, clock.instant());
            }
            case Lookup.NotFound<Reservation> ignored -> new Result.NotFound();
        };
    }

    private Result resolveAfterConflict(Reservation.Active previous, Optional<CancellationReason> reason) {
        return switch (reservationReader.findById(previous.reservationId())) {
            case Lookup.Found<Reservation>(Reservation reloaded) -> {
                Instant retryNow = clock.instant();
                if (!(reloaded instanceof Reservation.Active reloadedActive)) {
                    yield rejectNonActive(reloaded, reason, retryNow);
                }
                if (reloadedActive.isExpiredAt(retryNow)) {
                    yield expireInlineAndReject(reloadedActive, reason, retryNow);
                }
                yield new Result.ConcurrentConflict();
            }
            case Lookup.NotFound<Reservation> ignored -> new Result.NotFound();
        };
    }

    private Result rejectNonActive(
            Reservation reservation, Optional<CancellationReason> reason, Instant now) {
        return switch (reservation.cancel(reason, now)) {
            case TransitionResult.Rejected<
                    Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action>(var action, var msg) ->
                    new Result.InvalidState(reservation, action, msg);
            case TransitionResult.Transitioned<
                    Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action> ignored ->
                    throw new IllegalStateException("Expected terminal reservation state");
        };
    }

    private Result resolveIdempotencyConflict(UUID idempotencyKey, String expectedFingerprint) {
        return switch (idempotencyStore.find(idempotencyKey)) {
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing) ->
                    resolveExistingIdempotency(existing, expectedFingerprint);
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> ignored ->
                    new Result.IdempotencyKeyReused();
        };
    }

    private Result resolveExistingIdempotency(
            IdempotencyStore.IdempotencyRecord existing, String expectedFingerprint) {
        if (!OPERATION.equals(existing.operation()) || !expectedFingerprint.equals(existing.fingerprint())) {
            return new Result.IdempotencyKeyReused();
        }
        return switch (reservationReader.findById(existing.resourceId())) {
            case Lookup.Found<Reservation>(Reservation reservation) ->
                    new Result.Replayed(reservation.projectIfExpired(clock.instant()));
            case Lookup.NotFound<Reservation> ignored ->
                    throw new IllegalStateException(
                            "Idempotency record references missing reservation: "
                                    + existing.resourceId().value());
        };
    }

    private static String fingerprint(
            UserId userId, String reservationId, Optional<CancellationReason> reason) {
        return userId.value() + ":" + reservationId + ":" + reason.map(CancellationReason::value).orElse("");
    }
}
