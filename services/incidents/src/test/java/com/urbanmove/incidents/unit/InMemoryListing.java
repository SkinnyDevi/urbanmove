package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader.ListResult;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Listado en memoria con el orden y la paginación de los índices; el cursor es el último id devuelto. */
record InMemoryListing(List<Incident> incidents) {

    private static final Comparator<Incident> NEWEST_FIRST = Comparator
            .comparing(InMemoryListing::reportedMillisecond)
            .thenComparing(InMemoryListing::idOf)
            .reversed();

    ListResult list(IncidentFilter filter, PageRequest page) {
        List<Incident> sorted = incidents.stream().sorted(NEWEST_FIRST).toList();
        if (page.cursor().isEmpty()) {
            return pageOf(sorted, filter, page.limit().value());
        }
        int last = sorted.stream().map(InMemoryListing::idOf).toList().indexOf(page.cursor().get());
        return last < 0
                ? new ListResult.InvalidCursor()
                : pageOf(sorted.subList(last + 1, sorted.size()), filter, page.limit().value());
    }

    static String idOf(Incident incident) {
        return incident.report().incidentId().value();
    }

    private static Instant reportedMillisecond(Incident incident) {
        return incident.report().reportedAt().truncatedTo(ChronoUnit.MILLIS);
    }

    private static ListResult pageOf(List<Incident> candidates, IncidentFilter filter, int limit) {
        List<Incident> matching = candidates.stream().filter(new FilterMatch(filter)::accepts).toList();
        if (matching.size() <= limit) {
            return new ListResult.Listed(new IncidentPage(matching, Optional.empty()));
        }
        List<Incident> items = matching.subList(0, limit);
        return new ListResult.Listed(new IncidentPage(items, Optional.of(idOf(items.getLast()))));
    }
}
