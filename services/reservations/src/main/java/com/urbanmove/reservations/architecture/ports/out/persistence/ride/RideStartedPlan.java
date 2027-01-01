package com.urbanmove.reservations.architecture.ports.out.persistence.ride;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Plan transaccional completo a ejecutar atómicamente en `TX-RIDE-STARTED`. */
public record RideStartedPlan(
        UUID eventId,
        Instant processedAt,
        Optional<ActiveRideWrite> activeRideWrite,
        Optional<VehicleId> guardVehicleHoldAbsent,
        List<RideStartedEffect> effects) {

    public RideStartedPlan {
        effects = List.copyOf(effects);
    }

    /** Escritura condicional del marcador `VEHICLE#<vehicleId>#RIDE` con guarda contra `RIDE_ENDED#<rideId>`. */
    public record ActiveRideWrite(
            VehicleId vehicleId, RideId rideId, UserId userId, Instant startedAt, Instant markerExpiresAt) {}
}
