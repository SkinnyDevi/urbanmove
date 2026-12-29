package com.urbanmove.incidents.architecture.model.incident;

import java.util.List;
import java.util.Optional;

/** Página de incidencias, las más recientes primero. */
public record IncidentPage(List<Incident> items, Optional<String> nextCursor) {

    public IncidentPage {
        items = List.copyOf(items);
    }
}
