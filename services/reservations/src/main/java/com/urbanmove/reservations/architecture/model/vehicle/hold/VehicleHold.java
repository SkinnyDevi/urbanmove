package com.urbanmove.reservations.architecture.model.vehicle.hold;

import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;

/** Estado del apartado (hold) sobre un vehículo: activo o ausente, sin nulos en el dominio. */
public sealed interface VehicleHold permits ActiveHold, EmptyHold {

    VehicleId vehicleId();

    default VehicleHold projectIfExpired(Instant now) {
        return this;
    }
}
