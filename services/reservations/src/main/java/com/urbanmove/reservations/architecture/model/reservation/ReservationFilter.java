package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.util.Optional;
import java.util.Set;

/** Filtros del listado; un conjunto de estados vacío no filtra por estado. */
public record ReservationFilter(
        Set<State> states, Optional<UserId> userId, Optional<VehicleId> vehicleId, Optional<ZoneId> zoneId) {

    public ReservationFilter {
        states = Set.copyOf(states);
    }

    public ReservationFilter withUser(UserId user) {
        return new ReservationFilter(states, Optional.of(user), vehicleId, zoneId);
    }

    /** Estado por el que se puede filtrar. */
    public enum State {
        ACTIVE,
        CANCELLED,
        EXPIRED,
        CONVERTED
    }
}
