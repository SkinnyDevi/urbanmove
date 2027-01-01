package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Reserva vigente durante su ventana de validez (`status = ACTIVE`). */
public record ActiveReservation(ReservationDetails details, long version) implements Reservation {

    public ActiveReservation {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
    }

    public static ReservationChange<ActiveReservation> create(ReservationDetails details) {
        DomainEvent event = new DomainEvent.VehicleReserved(details, details.window().reservedAt());
        return new ReservationChange<>(new ActiveReservation(details, 1L), List.of(event));
    }

    public boolean isExpiredAt(Instant now) {
        return details.window().isExpiredAt(now);
    }

    /** Vista de lectura: conserva la versión porque no escribe nada. */
    @Override
    public Reservation projectIfExpired(Instant now) {
        return isExpiredAt(now) ? new ExpiredReservation(details, version, expiresAt()) : this;
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> cancel(
            Optional<CancellationReason> reason, Instant now) {
        if (isExpiredAt(now)) {
            return new TransitionResult.Rejected<>(Action.CANCEL, "Cannot cancel an expired reservation.");
        }
        return new TransitionResult.Transitioned<>(cancelled(reason, now));
    }

    @Override
    public TransitionResult<ReservationChange<CancelledReservation>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt) {
        if (!reason.isSystemCompensation()) {
            return new TransitionResult.Rejected<>(
                    Action.CANCEL, "Compensation requires a SYSTEM_COMPENSATION reason.");
        }
        if (isExpiredAt(overlapAt)) {
            return new TransitionResult.Rejected<>(
                    Action.CANCEL, "Cannot compensate a reservation already expired at overlap instant.");
        }
        return new TransitionResult.Transitioned<>(cancelled(Optional.of(reason), now));
    }

    @Override
    public TransitionResult<ReservationChange<ExpiredReservation>, Action> expire(Instant asOf) {
        if (!isExpiredAt(asOf)) {
            return new TransitionResult.Rejected<>(
                    Action.EXPIRE, "Cannot expire an ACTIVE reservation before expiresAt.");
        }
        ExpiredReservation expired = new ExpiredReservation(details, version + 1L, expiresAt());
        DomainEvent event = new DomainEvent.ReservationExpired(details, expiresAt(), expiresAt());
        return new TransitionResult.Transitioned<>(new ReservationChange<>(expired, List.of(event)));
    }

    @Override
    public TransitionResult<ConvertedReservation, Action> convert(RideId rideId, Instant now) {
        return new TransitionResult.Transitioned<>(new ConvertedReservation(details, version + 1L, now, rideId));
    }

    private ReservationChange<CancelledReservation> cancelled(Optional<CancellationReason> reason, Instant now) {
        DomainEvent event = new DomainEvent.ReservationCancelled(details, reason, now);
        return new ReservationChange<>(new CancelledReservation(details, version + 1L, now, reason), List.of(event));
    }
}
