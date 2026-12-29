package com.urbanmove.incidents.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.util.UUID;

/** Los cuatro puertos de persistencia sobre los mismos datos. */
public record PersistencePorts(
        IncidentReader reader, IncidentWriter writer, IdempotencyStore keys, RelayQueue queue) {

    /** Guarda la incidencia en cualquier estado usando solo los puertos. */
    public void seed(Incident incident) {
        Open reported = Open.from(incident.report());
        assertEquals(new IncidentWriter.Saved(), writer.create(reported, newKeyFor(incident)));
        if (!incident.equals(reported)) {
            assertEquals(new RelayQueue.SaveResult.Saved(), queue.save(incident, reported.version()));
        }
    }

    public Incident stored(IncidentId incidentId) {
        return switch (reader.findById(incidentId)) {
            case Lookup.Found<Incident>(var incident) -> incident;
            case Lookup.NotFound<Incident> ignored -> throw new AssertionError(incidentId + " is not stored");
        };
    }

    public static IdempotencyRecord newKeyFor(Incident incident) {
        return new IdempotencyRecord(UUID.randomUUID(), "fingerprint", incident.report().incidentId());
    }
}
