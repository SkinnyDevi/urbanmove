package com.urbanmove.incidents.architecture.ports.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import java.time.Instant;
import java.util.List;

/** Puerto de la cola de relés pendientes. */
public interface RelayQueue {

    /** Incidencias con el relé vencido; pueden llegar atrasadas, y la versión esperada lo detecta al guardar. */
    List<Incident> findDue(Instant now, int limit);

    SaveResult save(Incident incident, long expectedVersion);

    /** Resultado de guardar un cambio de relé. */
    sealed interface SaveResult {

        /** Cambio guardado. */
        record Saved() implements SaveResult {
        }

        /** La incidencia ya no tiene la versión esperada. */
        record VersionConflict() implements SaveResult {
        }

        /** Otra escritura simultánea impidió esta; se puede repetir. */
        record TransientConflict() implements SaveResult {
        }
    }
}
