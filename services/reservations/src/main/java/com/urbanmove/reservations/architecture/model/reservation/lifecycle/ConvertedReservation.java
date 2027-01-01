package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import java.time.Instant;
import java.util.Optional;

/** Reserva convertida en un viaje activo al consumir `RideStarted` (`status = CONVERTED`). */
public record ConvertedReservation(ReservationDetails details, long version, Instant convertedAt, RideId rideId)
        implements Reservation {

    public ConvertedReservation {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (convertedAt.isBefore(details.window().reservedAt())) {
            throw new IllegalArgumentException("convertedAt must not be before reservedAt");
        }
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> cancel(
            Optional<CancellationReason> reason, Instant now) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot cancel a CONVERTED reservation.");
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt) {
        return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot compensate a CONVERTED reservation.");
    }

    @Override
    public TransitionResult<ReservationChange<ExpiredReservation>, Action> expire(Instant asOf) {
        return new TransitionResult.Rejected<>(Action.EXPIRE, "Cannot expire a CONVERTED reservation.");
    }

    @Override
    public TransitionResult<ConvertedReservation, Action> convert(RideId rideId, Instant now) {
        return new TransitionResult.Rejected<>(Action.CONVERT, "Reservation is already CONVERTED.");
    }
}
