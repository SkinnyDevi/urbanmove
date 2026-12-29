package com.urbanmove.incidents.architecture.ports.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;

/** Puerto de escritura atómica de una incidencia, su relé y la clave de idempotencia. */
public interface IncidentWriter {

    CreateResult create(Open incident, IdempotencyRecord idempotency);

    UpdateResult update(Incident incident, long expectedVersion, IdempotencyRecord idempotency);

    /** Resultado de crear. */
    sealed interface CreateResult {
    }

    /** Resultado de actualizar. */
    sealed interface UpdateResult {
    }

    /** Todo guardado. */
    record Saved() implements CreateResult, UpdateResult {
    }

    /** La clave de idempotencia ya existía y no se ha guardado nada. */
    record KeyAlreadyUsed() implements CreateResult, UpdateResult {
    }

    /** La incidencia ya no tiene la versión esperada. */
    record VersionConflict() implements UpdateResult {
    }

    /** Otra escritura simultánea sobre los mismos datos impidió esta; se puede repetir. */
    record TransientConflict() implements CreateResult, UpdateResult {
    }
}
