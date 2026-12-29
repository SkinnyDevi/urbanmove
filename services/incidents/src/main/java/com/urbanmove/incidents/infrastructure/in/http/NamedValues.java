package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/** Valores que el contrato admite, por su nombre publicado. */
record NamedValues<T>(Map<String, T> byName) {

    static NamedValues<IncidentType> incidentTypes() {
        Stream<IncidentType> types = Stream.concat(
                Stream.of(IncidentType.WithOrder.values()), Stream.of(IncidentType.WithoutOrder.values()));
        return of(types.toList(), IncidentType::name);
    }

    static NamedValues<IncidentFilter.State> incidentStates() {
        return of(List.of(IncidentFilter.State.values()), Enum::name);
    }

    private static <T> NamedValues<T> of(List<T> values, Function<T, String> nameOf) {
        Map<String, T> byName = new LinkedHashMap<>();
        for (T value : values) {
            byName.put(nameOf.apply(value), value);
        }
        return new NamedValues<>(byName);
    }

    ParseResult<T> parse(String name) {
        return byName.containsKey(name)
                ? new ParseResult.Valid<>(byName.get(name))
                : new ParseResult.Invalid<>("must be one of " + String.join(", ", byName.keySet()));
    }
}
