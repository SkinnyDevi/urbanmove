package com.urbanmove.incidents.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.Optional;
import java.util.Set;

/** Filtros de listado con una sola condición. */
public interface Filters {

    IncidentFilter NONE = states();

    static IncidentFilter states(State... states) {
        return new IncidentFilter(
                Set.of(states), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty());
    }

    static IncidentFilter type(IncidentType type) {
        return new IncidentFilter(
                Set.of(), Optional.of(type), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    static IncidentFilter vehicle(String vehicleId) {
        return new IncidentFilter(
                Set.of(), Optional.empty(), Optional.of(new VehicleId(vehicleId)), Optional.empty(),
                Optional.empty(), Optional.empty());
    }

    static IncidentFilter zone(String zoneId) {
        return new IncidentFilter(
                Set.of(), Optional.empty(), Optional.empty(), Optional.of(new ZoneId(zoneId)), Optional.empty(),
                Optional.empty());
    }

    static IncidentFilter technician(UserId technicianId) {
        return new IncidentFilter(
                Set.of(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of(technicianId));
    }
}
