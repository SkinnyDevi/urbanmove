package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Agregado de reserva modelado como jerarquía sellada de estados (`ACTIVE -> CANCELLED | EXPIRED | CONVERTED`). */
public sealed interface Reservation
        permits ActiveReservation, CancelledReservation, ExpiredReservation, ConvertedReservation {

    ReservationDetails details();

    long version();

    TransitionResult<ReservationChange<CancelledReservation>, Action> cancel(
            Optional<CancellationReason> reason, Instant now);

    /** Cancelación del sistema: exige motivo `SYSTEM_COMPENSATION` y que el apartado siguiera vigente en `overlapAt`. */
    TransitionResult<ReservationChange<CancelledReservation>, Action> compensate(
            CancellationReason reason, Instant now, Instant overlapAt);

    TransitionResult<ReservationChange<ExpiredReservation>, Action> expire(Instant asOf);

    TransitionResult<ConvertedReservation, Action> convert(RideId rideId, Instant now);

    default Reservation projectIfExpired(Instant now) {
        return this;
    }

    default ReservationId reservationId() {
        return details().reservationId();
    }

    default VehicleId vehicleId() {
        return details().vehicleId();
    }

    default VehicleType vehicleType() {
        return details().vehicleType();
    }

    default UserId userId() {
        return details().userId();
    }

    default ZoneId zoneId() {
        return details().zoneId();
    }

    default Instant reservedAt() {
        return details().window().reservedAt();
    }

    default Instant expiresAt() {
        return details().window().expiresAt();
    }

    default UUID originCorrelationId() {
        return details().originCorrelationId();
    }

    /** Acción de transición sobre la máquina de estados de la reserva. */
    enum Action {
        CANCEL,
        EXPIRE,
        CONVERT
    }
}
