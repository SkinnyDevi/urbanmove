package com.urbanmove.incidents.architecture.ports.in.incident;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;

/** Puerto de entrada para listar incidencias. */
public interface ListIncidents {

    Outcome execute(Query query);

    /** Filtros y página pedidos. */
    record Query(Caller caller, IncidentFilter filter, PageRequest page) {
    }

    /** Resultado del listado. */
    sealed interface Outcome {

        /** Página de incidencias visibles para quien llama. */
        record Listed(IncidentPage page) implements Outcome {
        }

        /** Quien llama pide incidencias que no puede ver. */
        record Forbidden() implements Outcome {
        }

        /** El cursor no es válido. */
        record InvalidCursor() implements Outcome {
        }
    }
}
