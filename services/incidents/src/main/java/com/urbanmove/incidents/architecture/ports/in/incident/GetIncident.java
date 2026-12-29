package com.urbanmove.incidents.architecture.ports.in.incident;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;

/** Puerto de entrada para consultar una incidencia. */
public interface GetIncident {

    Outcome execute(Query query);

    /** Incidencia pedida y quién la pide. */
    record Query(Caller caller, IncidentId incidentId) {
    }

    /** Resultado de la consulta. */
    sealed interface Outcome {

        /** La incidencia en su estado actual. */
        record Found(Incident incident) implements Outcome {
        }

        /** No existe. */
        record NotFound(IncidentId incidentId) implements Outcome {
        }

        /** Quien llama no puede verla. */
        record Forbidden() implements Outcome {
        }
    }
}
