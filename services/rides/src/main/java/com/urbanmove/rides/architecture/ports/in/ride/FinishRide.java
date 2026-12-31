package com.urbanmove.rides.architecture.ports.in.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada para finalizar un viaje (`POST /rides/{rideId}/finish`). */
public interface FinishRide {

    Outcome execute(Command command);

    record Command(
            Caller caller,
            RideId rideId,
            ZoneId destinationZoneId,
            Optional<DistanceKm> distanceKm,
            UUID idempotencyKey,
            UUID correlationId) {}

    sealed interface Outcome {

        record Finished(FinishedRide ride) implements Outcome {}

        record AlreadyFinished(FinishedRide ride) implements Outcome {}

        record NotFound(RideId rideId) implements Outcome {}

        record Forbidden() implements Outcome {}

        record InvalidDestinationZone(ZoneId destinationZoneId) implements Outcome {}

        record InvalidStateTransition(String currentState) implements Outcome {}

        record IdempotencyKeyReused() implements Outcome {}

        record ConcurrentConflict() implements Outcome {}

        record DependencyUnavailable(String service) implements Outcome {}
    }
}
