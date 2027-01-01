package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import java.util.Optional;
import java.util.Set;

/** Filtros del listado; un conjunto de estados vacío no filtra por estado. */
public record RideFilter(
        Set<State> states,
        Optional<UserId> userId,
        Optional<VehicleId> vehicleId,
        Optional<ZoneId> originZoneId,
        Optional<ZoneId> destinationZoneId) {

    public RideFilter {
        states = Set.copyOf(states);
    }

    public RideFilter withUser(UserId user) {
        return new RideFilter(states, Optional.of(user), vehicleId, originZoneId, destinationZoneId);
    }

    /** Estado por el que se puede filtrar. */
    public enum State {
        ACTIVE,
        FINISHED
    }
}
