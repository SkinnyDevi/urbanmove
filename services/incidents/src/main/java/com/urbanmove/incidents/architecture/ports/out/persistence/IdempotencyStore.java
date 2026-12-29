package com.urbanmove.incidents.architecture.ports.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import java.util.UUID;

/** Puerto de lectura consistente de las claves de idempotencia ya confirmadas. */
public interface IdempotencyStore {

    Lookup<IdempotencyRecord> find(UUID key);

    /** Clave usada, huella de su petición e incidencia afectada. */
    record IdempotencyRecord(UUID key, String fingerprint, IncidentId incidentId) {
    }
}
