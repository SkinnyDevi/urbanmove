package com.urbanmove.rides.architecture.usecases.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso `GET /rides`: enruta consultas por usuario (`gsi2`), activos globales (`gsi1`) o histórico (`Scan`). */
public final class ListRidesUseCase implements ListRides {

    private final RideReader reader;

    public ListRidesUseCase(RideReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public Outcome execute(Query query) {
        if (!(query.caller() instanceof Caller.Human human) || !mayList(human, query.userId())) {
            return new Outcome.Forbidden();
        }
        return switch (reader.list(searchFor(human, query))) {
            case RideReader.ListOutcome.Listed(var page) -> new Outcome.Listed(page);
            case RideReader.ListOutcome.InvalidCursor ignored -> new Outcome.InvalidCursor();
        };
    }

    private static boolean mayList(Caller.Human human, Optional<UserId> requested) {
        return isStaff(human) || requested.isEmpty() || requested.get().equals(human.userId());
    }

    private static boolean isStaff(Caller.Human human) {
        return human.hasRole(Role.ADMIN) || human.hasRole(Role.MAINTENANCE);
    }

    /** Quien no es personal solo ve sus propios viajes, pida o no un `userId`. */
    private static RideReader.SearchQuery searchFor(Caller.Human human, Query query) {
        Optional<UserId> userId = isStaff(human) ? query.userId() : Optional.of(human.userId());
        return new RideReader.SearchQuery(
                userId,
                query.statuses(),
                query.vehicleId(),
                query.originZoneId(),
                query.destinationZoneId(),
                query.limit(),
                query.cursor());
    }
}
