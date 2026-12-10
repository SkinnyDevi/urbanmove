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
        boolean privileged =
                query.caller().roles().contains(Role.ADMIN) || query.caller().roles().contains(Role.MAINTENANCE);
        Optional<UserId> effectiveUserId;
        if (privileged) {
            effectiveUserId = query.userId();
        } else {
            if (!(query.caller() instanceof Caller.Human human)) {
                return new Outcome.Forbidden();
            }
            if (query.userId().isPresent() && !query.userId().get().equals(human.userId())) {
                return new Outcome.Forbidden();
            }
            effectiveUserId = Optional.of(human.userId());
        }

        RideReader.SearchQuery search = new RideReader.SearchQuery(
                effectiveUserId,
                query.statuses(),
                query.vehicleId(),
                query.originZoneId(),
                query.destinationZoneId(),
                query.limit(),
                query.cursor());

        return switch (reader.list(search)) {
            case RideReader.ListOutcome.Listed(var page) -> new Outcome.Listed(page);
            case RideReader.ListOutcome.InvalidCursor ignored -> new Outcome.InvalidCursor();
        };
    }
}
