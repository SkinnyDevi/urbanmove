package com.urbanmove.incidents.architecture.ports.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.ports.out.Lookup;

/** Puerto de lectura de incidencias. */
public interface IncidentReader {

    /** Lectura consistente: ve toda escritura ya confirmada. */
    Lookup<Incident> findById(IncidentId incidentId);

    ListResult list(IncidentFilter filter, PageRequest page);

    /** Resultado del listado. */
    sealed interface ListResult {

        /** Página que cumple los filtros. */
        record Listed(IncidentPage page) implements ListResult {
        }

        /** El cursor no lo emitió este listado. */
        record InvalidCursor() implements ListResult {
        }
    }
}
