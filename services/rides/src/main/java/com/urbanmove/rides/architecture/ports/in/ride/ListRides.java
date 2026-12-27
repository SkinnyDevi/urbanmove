package com.urbanmove.rides.architecture.ports.in.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Puerto de entrada para listar viajes con filtros y paginación (`GET /rides`). */
public interface ListRides {

    Outcome execute(Query query);

    enum StateFilter {
        ACTIVE,
        FINISHED
    }

    record Query(
            Caller caller,
            Set<StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> originZoneId,
            Optional<ZoneId> destinationZoneId,
            int limit,
            Optional<String> cursor) {

        public Query {
            statuses = Set.copyOf(statuses);
        }
    }

    record RidePage(List<Ride> items, Optional<String> nextCursor) {

        public RidePage {
            items = List.copyOf(items);
        }
    }

    sealed interface Outcome permits Outcome.Listed, Outcome.Forbidden, Outcome.InvalidCursor {

        record Listed(RidePage page) implements Outcome {
        }

        record Forbidden() implements Outcome {
        }

        record InvalidCursor() implements Outcome {
        }
    }
}
