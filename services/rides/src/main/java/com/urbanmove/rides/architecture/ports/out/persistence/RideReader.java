package com.urbanmove.rides.architecture.ports.out.persistence;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.Lookup;

/** Puerto de lectura consistente de viajes, candados activos y consultas paginadas. */
public interface RideReader {

    Lookup<Ride> findById(RideId rideId);

    Lookup<RideId> findActiveVehicleRide(VehicleId vehicleId);

    Lookup<RideId> findActiveUserRide(UserId userId);

    ListOutcome list(RideFilter filter, PageRequest page);

    sealed interface ListOutcome {

        record Listed(ListRides.RidePage page) implements ListOutcome {}

        record InvalidCursor() implements ListOutcome {}
    }
}
