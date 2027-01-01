package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import java.time.Instant;
import java.util.Optional;

/** Reserva cancelada por el usuario o por compensación automática del sistema (`status = CANCELLED`). */
public record CancelledReservation(
        ReservationDetails details, long version, Instant cancelledAt, Optional<CancellationReason> cancellationReason)
        implements Reservation {

    public CancelledReservation {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (cancelledAt.isBefore(details.window().reservedAt())) {
            throw new IllegalArgumentException("cancelledAt must not be before reservedAt");
        }
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> cancel(
            Optional<CancellationReason> reason, Instant now) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Reservation is already CANCELLED.");
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Reservation is already CANCELLED.");
    }

    @Override
    public TransitionResult<ReservationChange<ExpiredReservation>, Action> expire(Instant asOf) {
        return new TransitionResult.Rejected<>(Action.EXPIRE, "Cannot expire a CANCELLED reservation.");
    }

    @Override
    public TransitionResult<ConvertedReservation, Action> convert(RideId rideId, Instant now) {
        return new TransitionResult.Rejected<>(Action.CONVERT, "Cannot convert a CANCELLED reservation.");
    }
}
