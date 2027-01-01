package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import java.time.Instant;
import java.util.Optional;

/** Reserva caducada al superar su ventana de vigencia (`status = EXPIRED`, `expiredAt = expiresAt`). */
public record ExpiredReservation(ReservationDetails details, long version, Instant expiredAt)
        implements Reservation {

    public ExpiredReservation {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (expiredAt.isBefore(details.window().reservedAt())) {
            throw new IllegalArgumentException("expiredAt must not be before reservedAt");
        }
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> cancel(
            Optional<CancellationReason> reason, Instant now) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot cancel an EXPIRED reservation.");
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot compensate an EXPIRED reservation.");
    }

    @Override
    public TransitionResult<ReservationChange<ExpiredReservation>, Action> expire(Instant asOf) {
        return new TransitionResult.Rejected<>(Action.EXPIRE, "Reservation is already EXPIRED.");
    }

    @Override
    public TransitionResult<ConvertedReservation, Action> convert(RideId rideId, Instant now) {
        return new TransitionResult.Rejected<>(Action.CONVERT, "Cannot convert an EXPIRED reservation.");
    }
}
