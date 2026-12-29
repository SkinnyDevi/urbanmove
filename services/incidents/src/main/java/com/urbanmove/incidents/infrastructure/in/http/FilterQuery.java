package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/** Filtros de `GET /incidents`. */
record FilterQuery(IncidentFilter filter) {

    static Parsed<FilterQuery> parse(QueryParameters query) {
        Parsed<Optional<Set<IncidentFilter.State>>> states =
                query.named("status").optional(FilterQuery::parseStates);
        Parsed<Optional<IncidentType>> type = query.named("type").optional(NamedValues.incidentTypes()::parse);
        Parsed<Optional<VehicleId>> vehicleId = query.named("vehicleId").optional(VehicleId::parse);
        Parsed<Optional<ZoneId>> zoneId = query.named("zoneId").optional(ZoneId::parse);
        Parsed<Optional<UserId>> userId = query.named("userId").optional(UserId::parse);
        Parsed<Optional<UserId>> technicianId = query.named("technicianId").optional(UserId::parse);
        if (states instanceof Parsed.Valid<Optional<Set<IncidentFilter.State>>>(var validStates)
                && type instanceof Parsed.Valid<Optional<IncidentType>>(var validType)
                && vehicleId instanceof Parsed.Valid<Optional<VehicleId>>(var validVehicle)
                && zoneId instanceof Parsed.Valid<Optional<ZoneId>>(var validZone)
                && userId instanceof Parsed.Valid<Optional<UserId>>(var validUser)
                && technicianId instanceof Parsed.Valid<Optional<UserId>>(var validTechnician)) {
            return new Parsed.Valid<>(new FilterQuery(new IncidentFilter(
                    validStates.orElse(Set.of()), validType, validVehicle, validZone, validUser, validTechnician)));
        }
        return new Parsed.Invalid<>(Parsed.errorsOf(states, type, vehicleId, zoneId, userId, technicianId));
    }

    /** Estados separados por comas, sin espacios ni huecos. */
    private static ParseResult<Set<IncidentFilter.State>> parseStates(String list) {
        Set<IncidentFilter.State> states = EnumSet.noneOf(IncidentFilter.State.class);
        for (String name : list.split(",", -1)) {
            switch (NamedValues.incidentStates().parse(name)) {
                case ParseResult.Valid<IncidentFilter.State>(var state) -> states.add(state);
                case ParseResult.Invalid<IncidentFilter.State>(var reason) -> {
                    return new ParseResult.Invalid<>("each status " + reason);
                }
            }
        }
        return new ParseResult.Valid<>(states);
    }
}
