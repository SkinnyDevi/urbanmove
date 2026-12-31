package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.infrastructure.in.http.RequestParser.NamedValues;
import com.urbanmove.incidents.infrastructure.in.http.RequestParser.Parameter;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedErrors;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedValue;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Query de la petición; un valor que no se pudo decodificar llega como una lista vacía. */
record QueryParser(Map<String, List<String>> values) {

    static final String CURSOR = "cursor";

    private static final String UNREADABLE = "";
    private static final Limit DEFAULT_LIMIT = new Limit(50);
    private static final Pattern INTEGER = Pattern.compile("0|-?[1-9][0-9]{0,8}");

    /** Un nombre mal escrito dejaría el listado sin filtrar y sin avisar. */
    Parsed<QueryParser> onlyWith(String... accepted) {
        return List.of(accepted).containsAll(values.keySet())
                ? new ParsedValue<>(this)
                : Parsed.invalid("query", "only accepts " + String.join(", ", accepted));
    }

    Parsed<IncidentFilter> filter() {
        Parsed<Optional<Set<IncidentFilter.State>>> states = named("status").optional(QueryParser::parseStates);
        Parsed<Optional<IncidentType>> type = named("type").optional(NamedValues.incidentTypes()::parse);
        Parsed<Optional<VehicleId>> vehicleId = named("vehicleId").optional(VehicleId::parse);
        Parsed<Optional<ZoneId>> zoneId = named("zoneId").optional(ZoneId::parse);
        Parsed<Optional<UserId>> userId = named("userId").optional(UserId::parse);
        Parsed<Optional<UserId>> technicianId = named("technicianId").optional(UserId::parse);
        if (states instanceof ParsedValue<Optional<Set<IncidentFilter.State>>>(var validStates)
                && type instanceof ParsedValue<Optional<IncidentType>>(var validType)
                && vehicleId instanceof ParsedValue<Optional<VehicleId>>(var validVehicle)
                && zoneId instanceof ParsedValue<Optional<ZoneId>>(var validZone)
                && userId instanceof ParsedValue<Optional<UserId>>(var validUser)
                && technicianId instanceof ParsedValue<Optional<UserId>>(var validTechnician)) {
            return new ParsedValue<>(new IncidentFilter(
                    validStates.orElse(Set.of()), validType, validVehicle, validZone, validUser, validTechnician));
        }
        return new ParsedErrors<>(Parsed.errorsOf(states, type, vehicleId, zoneId, userId, technicianId));
    }

    /** El cursor lo comprueba quien lo emitió. */
    Parsed<PageRequest> page() {
        Parsed<Optional<Limit>> limit = named("limit").optional(QueryParser::parseLimit);
        Parsed<Optional<String>> cursor = named(CURSOR).optional(Valid::new);
        if (limit instanceof ParsedValue<Optional<Limit>>(var validLimit)
                && cursor instanceof ParsedValue<Optional<String>>(var validCursor)) {
            return new ParsedValue<>(new PageRequest(validLimit.orElse(DEFAULT_LIMIT), validCursor));
        }
        return new ParsedErrors<>(Parsed.errorsOf(limit, cursor));
    }

    private Parameter named(String name) {
        List<String> received = Optional.ofNullable(values.get(name)).orElse(List.of());
        boolean unreadable = received.isEmpty() && values.containsKey(name);
        return new Parameter(name, unreadable ? List.of(UNREADABLE) : received);
    }

    /** Estados separados por comas, sin espacios ni huecos. */
    private static ParseResult<Set<IncidentFilter.State>> parseStates(String list) {
        Set<IncidentFilter.State> states = EnumSet.noneOf(IncidentFilter.State.class);
        for (String name : list.split(",", -1)) {
            switch (NamedValues.incidentStates().parse(name)) {
                case Valid<IncidentFilter.State>(var state) -> states.add(state);
                case Invalid<IncidentFilter.State>(var reason) -> {
                    return new Invalid<>("each status " + reason);
                }
            }
        }
        return new Valid<>(states);
    }

    private static ParseResult<Limit> parseLimit(String raw) {
        return INTEGER.matcher(raw).matches()
                ? Limit.parse(Integer.parseInt(raw))
                : new Invalid<>("must be an integer between 1 and 200");
    }
}
