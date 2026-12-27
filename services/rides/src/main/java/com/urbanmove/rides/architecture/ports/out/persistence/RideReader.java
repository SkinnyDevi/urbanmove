package com.urbanmove.rides.architecture.ports.out.persistence;

import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import java.util.Optional;
import java.util.Set;

/** Puerto de lectura consistente de viajes, candados activos y consultas paginadas. */
public interface RideReader {

    Lookup<Ride> findById(RideId rideId);

    Lookup<RideId> findActiveVehicleRide(VehicleId vehicleId);

    Lookup<RideId> findActiveUserRide(UserId userId);

    ListOutcome list(SearchQuery query);

    record SearchQuery(
            Optional<UserId> userId,
            Set<ListRides.StateFilter> statuses,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> originZoneId,
            Optional<ZoneId> destinationZoneId,
            int limit,
            Optional<String> cursor) {

        public SearchQuery {
            statuses = Set.copyOf(statuses);
        }
    }

    sealed interface ListOutcome permits ListOutcome.Listed, ListOutcome.InvalidCursor {

        record Listed(ListRides.RidePage page) implements ListOutcome {
        }

        record InvalidCursor() implements ListOutcome {
        }
    }
}
