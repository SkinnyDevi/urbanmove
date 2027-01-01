package com.urbanmove.reservations.architecture.usecases.reservation.cancel;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.reservation.InlineExpiration;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/** Explica por qué una reserva ya no se puede cancelar, cerrando antes la que estuviera vencida. */
final class CancellationRefusal {

    private final ReservationReader reader;
    private final InlineExpiration expiration;
    private final Clock clock;

    CancellationRefusal(ReservationReader reader, InlineExpiration expiration, Clock clock) {
        this.reader = reader;
        this.expiration = expiration;
        this.clock = clock;
    }

    CancelReservation.Result ofClosed(Reservation closed, Optional<CancellationReason> reason) {
        return switch (closed.cancel(reason, clock.instant())) {
            case TransitionResult.Rejected<ReservationChange<CancelledReservation>, Reservation.Action>(
                    var action, var message) -> new CancelReservation.Result.InvalidState(closed, action, message);
            case TransitionResult.Transitioned<ReservationChange<CancelledReservation>, Reservation.Action> _ ->
                    throw new IllegalStateException("Expected terminal reservation state");
        };
    }

    CancelReservation.Result ofExpired(ActiveReservation active, Optional<CancellationReason> reason, Instant now) {
        return expiration.expire(active, now)
                .map(expired -> ofClosed(expired, reason))
                .orElseGet(() -> ofReloaded(active.reservationId(), reason));
    }

    /** Relee la reserva que otra escritura cambió mientras se cancelaba. */
    CancelReservation.Result afterConflict(ReservationId reservationId, Optional<CancellationReason> reason) {
        return switch (reader.findById(reservationId)) {
            case Lookup.Found<Reservation>(ActiveReservation active) -> ofStillActive(active, reason, clock.instant());
            case Lookup.Found<Reservation>(var closed) -> ofClosed(closed, reason);
            case Lookup.NotFound<Reservation> _ -> new CancelReservation.Result.NotFound();
        };
    }

    private CancelReservation.Result ofStillActive(
            ActiveReservation active, Optional<CancellationReason> reason, Instant now) {
        return active.isExpiredAt(now)
                ? ofExpired(active, reason, now)
                : new CancelReservation.Result.ConcurrentConflict();
    }

    private CancelReservation.Result ofReloaded(ReservationId reservationId, Optional<CancellationReason> reason) {
        return switch (reader.findById(reservationId)) {
            case Lookup.Found<Reservation>(ActiveReservation _) -> new CancelReservation.Result.ConcurrentConflict();
            case Lookup.Found<Reservation>(var closed) -> ofClosed(closed, reason);
            case Lookup.NotFound<Reservation> _ -> new CancelReservation.Result.NotFound();
        };
    }
}
