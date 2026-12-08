package com.urbanmove.rides.architecture.ports.in.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;

/** Puerto de entrada para consultar un viaje por identificador (`GET /rides/{rideId}`). */
public interface GetRide {

    Outcome execute(Query query);

    record Query(Caller caller, RideId rideId) {
    }

    sealed interface Outcome permits Outcome.Found, Outcome.NotFound, Outcome.Forbidden {

        record Found(Ride ride) implements Outcome {
        }

        record NotFound(RideId rideId) implements Outcome {
        }

        record Forbidden() implements Outcome {
        }
    }
}
