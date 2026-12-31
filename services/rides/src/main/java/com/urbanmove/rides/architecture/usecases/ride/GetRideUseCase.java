package com.urbanmove.rides.architecture.usecases.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.ports.in.ride.GetRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import java.util.Objects;

/** Caso de uso `GET /rides/{rideId}`: dueño del viaje, `maintenance` o `admin`; nunca tokens de servicio. */
public final class GetRideUseCase implements GetRide {

    private final RideReader reader;

    public GetRideUseCase(RideReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public Outcome execute(Query query) {
        if (!(query.caller() instanceof Caller.Human human)) {
            return new Outcome.Forbidden();
        }
        return switch (reader.findById(query.rideId())) {
            case Lookup.NotFound<Ride> ignored -> new Outcome.NotFound(query.rideId());
            case Lookup.Found<Ride>(var ride) -> {
                if (canView(human, ride)) {
                    yield new Outcome.Found(ride);
                }
                yield new Outcome.Forbidden();
            }
        };
    }

    private static boolean canView(Caller.Human caller, Ride ride) {
        return caller.hasRole(Role.ADMIN)
                || caller.hasRole(Role.MAINTENANCE)
                || caller.userId().equals(ride.userId());
    }
}
