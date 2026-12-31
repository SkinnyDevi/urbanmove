package com.urbanmove.incidents.architecture.usecases.incident;

import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import java.util.Objects;

/** Caso de uso: consultar una incidencia propia, o cualquiera si se atienden incidencias. */
public final class GetIncidentUseCase implements GetIncident {

    private final IncidentReader reader;

    public GetIncidentUseCase(IncidentReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public Outcome execute(Query query) {
        if (!(query.caller() instanceof HumanCaller human)) {
            return new Outcome.Forbidden();
        }
        return switch (reader.findById(query.incidentId())) {
            case Lookup.NotFound<Incident> ignored -> new Outcome.NotFound(query.incidentId());
            case Lookup.Found<Incident>(var incident) -> human.canViewIncidentsOf(incident.report().userId())
                    ? new Outcome.Found(incident)
                    : new Outcome.Forbidden();
        };
    }
}
