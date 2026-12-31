package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.Optional;
import java.util.Set;

/** Filtros del listado; un conjunto de estados vacío no filtra por estado. */
public record IncidentFilter(
        Set<State> states,
        Optional<IncidentType> type,
        Optional<VehicleId> vehicleId,
        Optional<ZoneId> zoneId,
        Optional<UserId> userId,
        Optional<UserId> technicianId) {

    public IncidentFilter {
        states = Set.copyOf(states);
    }

    public IncidentFilter reportedBy(UserId reporterId) {
        return new IncidentFilter(states, type, vehicleId, zoneId, Optional.of(reporterId), technicianId);
    }

    /** Estado por el que se puede filtrar. */
    public enum State {
        OPEN,
        IN_PROGRESS,
        RESOLVED,
        REJECTED
    }
}
