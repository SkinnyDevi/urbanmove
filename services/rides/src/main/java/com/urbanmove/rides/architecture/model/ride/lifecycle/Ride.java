package com.urbanmove.rides.architecture.model.ride.lifecycle;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingStrategy;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.Optional;

/** Agregado de viaje modelado como jerarquía sellada de estados (`ACTIVE -> FINISHED`). */
public sealed interface Ride permits ActiveRide, FinishedRide {

    RideDetails details();

    long version();

    TransitionResult<RideChange<FinishedRide>, Action> finish(
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            Instant finishedAt,
            RidePricingStrategy pricingStrategy);

    default RideId rideId() {
        return details().rideId();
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

    default Optional<ReservationId> reservationId() {
        return details().reservationId();
    }

    default ZoneId originZoneId() {
        return details().originZoneId();
    }

    default Instant startedAt() {
        return details().startedAt();
    }

    /** Acción de transición sobre la máquina de estados del viaje. */
    enum Action {
        FINISH
    }
}
