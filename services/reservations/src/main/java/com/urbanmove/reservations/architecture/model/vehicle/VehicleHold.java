package com.urbanmove.reservations.architecture.model.vehicle;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import java.time.Instant;

/** Estado del apartado (hold) sobre un vehículo: activo o ausente, sin nulos en el dominio. */
public sealed interface VehicleHold permits VehicleHold.Active, VehicleHold.Empty {

    VehicleId vehicleId();

    default VehicleHold projectIfExpired(Instant now) {
        return this;
    }

    /** Apartado vigente registrado sobre un vehículo por una reserva concreta. */
    record Active(
            VehicleId vehicleId,
            ReservationId reservationId,
            UserId userId,
            Instant expiresAt) implements VehicleHold {

        public boolean isExpiredAt(Instant now) {
            return !now.isBefore(expiresAt);
        }

        @Override
        public VehicleHold projectIfExpired(Instant now) {
            return isExpiredAt(now) ? new Empty(vehicleId) : this;
        }
    }

    /** Ausencia de apartado activo sobre el vehículo. */
    record Empty(VehicleId vehicleId) implements VehicleHold {
    }
}
