package com.urbanmove.incidents.infrastructure.in.http;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Query de la petición; un valor que no se pudo decodificar llega como una lista vacía. */
record QueryParameters(Map<String, List<String>> values) {

    private static final String UNREADABLE = "";

    Parameter named(String name) {
        List<String> received = Optional.ofNullable(values.get(name)).orElse(List.of());
        boolean unreadable = received.isEmpty() && values.containsKey(name);
        return new Parameter(name, unreadable ? List.of(UNREADABLE) : received);
    }

    /** Un nombre mal escrito dejaría el listado sin filtrar y sin avisar. */
    Parsed<QueryParameters> onlyWith(String... accepted) {
        return List.of(accepted).containsAll(values.keySet())
                ? new Parsed.Valid<>(this)
                : Parsed.invalid("query", "only accepts " + String.join(", ", accepted));
    }
}
