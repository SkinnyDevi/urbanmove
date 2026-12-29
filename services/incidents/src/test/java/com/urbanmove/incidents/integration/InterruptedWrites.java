package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.persistence.PersistencePorts;
import com.urbanmove.incidents.unit.Rivals;
import java.time.Instant;
import java.util.List;

/** Escrituras reales precedidas, una a una, por lo que otro proceso escribe justo antes. */
record InterruptedWrites(PersistencePorts ports, Rivals rivals) implements IncidentWriter, RelayQueue {

    @Override
    public CreateResult create(Open incident, IdempotencyRecord idempotency) {
        rivals.runNext();
        return ports.writer().create(incident, idempotency);
    }

    @Override
    public UpdateResult update(Incident incident, long expectedVersion, IdempotencyRecord idempotency) {
        rivals.runNext();
        return ports.writer().update(incident, expectedVersion, idempotency);
    }

    @Override
    public List<Incident> findDue(Instant now, int limit) {
        return ports.queue().findDue(now, limit);
    }

    @Override
    public SaveResult save(Incident incident, long expectedVersion) {
        rivals.runNext();
        return ports.queue().save(incident, expectedVersion);
    }
}
