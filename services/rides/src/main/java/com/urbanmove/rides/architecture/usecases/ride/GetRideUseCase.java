package com.urbanmove.rides.architecture.usecases.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.ports.in.ride.GetRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import java.util.Objects;

/** Caso de uso `GET /rides/{rideId}`: dueño del viaje, `maintenance` o `admin`. */
public final class GetRideUseCase implements GetRide {

    private final RideReader reader;

    public GetRideUseCase(RideReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public Outcome execute(Query query) {
        return switch (reader.findById(query.rideId())) {
            case Lookup.NotFound<Ride> ignored -> new Outcome.NotFound(query.rideId());
            case Lookup.Found<Ride>(var ride) -> {
                if (canView(query.caller(), ride)) {
                    yield new Outcome.Found(ride);
                }
                yield new Outcome.Forbidden();
            }
        };
    }

    private static boolean canView(Caller caller, Ride ride) {
        if (caller.roles().contains(Role.ADMIN) || caller.roles().contains(Role.MAINTENANCE)) {
            return true;
        }
        return caller instanceof Caller.Human human && human.userId().equals(ride.userId());
    }
}
