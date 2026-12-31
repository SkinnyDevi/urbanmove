package com.urbanmove.incidents.architecture.usecases.incident;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader.ListResult;
import java.util.Objects;

/** Caso de uso: listar incidencias, limitadas a las propias para quien no las atiende. */
public final class ListIncidentsUseCase implements ListIncidents {

    private final IncidentReader reader;

    public ListIncidentsUseCase(IncidentReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public Outcome execute(Query query) {
        if (!(query.caller() instanceof HumanCaller human)) {
            return new Outcome.Forbidden();
        }
        if (human.can(Permission.VIEW_ALL)) {
            return list(query.filter(), query);
        }
        UserId reporterId = query.filter().userId().orElse(human.userId());
        return human.canViewIncidentsOf(reporterId)
                ? list(query.filter().reportedBy(reporterId), query)
                : new Outcome.Forbidden();
    }

    private Outcome list(IncidentFilter filter, Query query) {
        return switch (reader.list(filter, query.page())) {
            case ListResult.Listed(var page) -> new Outcome.Listed(page);
            case ListResult.InvalidCursor ignored -> new Outcome.InvalidCursor();
        };
    }
}
