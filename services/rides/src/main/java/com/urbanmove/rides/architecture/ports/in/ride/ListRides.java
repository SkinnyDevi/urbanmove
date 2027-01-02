package com.urbanmove.rides.architecture.ports.in.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import java.util.List;
import java.util.Optional;

/** Puerto de entrada para listar viajes con filtros y paginación (`GET /rides`). */
public interface ListRides {

    Outcome execute(Query query);

    record Query(Caller caller, RideFilter filter, PageRequest page) {}

    record RidePage(List<Ride> items, Optional<String> nextCursor) {

        public RidePage {
            items = List.copyOf(items);
        }
    }

    sealed interface Outcome {

        record Listed(RidePage page) implements Outcome {}

        record Forbidden() implements Outcome {}

        record InvalidCursor() implements Outcome {}
    }
}
