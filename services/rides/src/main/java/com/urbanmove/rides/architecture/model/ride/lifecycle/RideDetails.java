package com.urbanmove.rides.architecture.model.ride.lifecycle;

import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.Optional;

/** Datos fijados al iniciar el viaje; `reservationId` es vacío si se inició sin reserva. */
public record RideDetails(
        RideId rideId,
        VehicleId vehicleId,
        VehicleType vehicleType,
        UserId userId,
        Optional<ReservationId> reservationId,
        ZoneId originZoneId,
        Instant startedAt) {}
