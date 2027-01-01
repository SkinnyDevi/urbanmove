package com.urbanmove.reservations.architecture.model.vehicle.hold;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;

/** Apartado registrado sobre un vehículo por una reserva concreta. */
public record ActiveHold(VehicleId vehicleId, ReservationId reservationId, UserId userId, Instant expiresAt)
        implements VehicleHold {

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }

    @Override
    public VehicleHold projectIfExpired(Instant now) {
        return isExpiredAt(now) ? new EmptyHold(vehicleId) : this;
    }
}
