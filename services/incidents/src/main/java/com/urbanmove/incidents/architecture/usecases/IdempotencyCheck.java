package com.urbanmove.incidents.architecture.usecases;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;

/** Decide si una petición es nueva, una repetición o una clave reutilizada. */
public final class IdempotencyCheck {

    private final IdempotencyStore store;
    private final IncidentReader reader;

    public IdempotencyCheck(IdempotencyStore store, IncidentReader reader) {
        this.store = store;
        this.reader = reader;
    }

    public Verdict verdictOn(IdempotentRequest request) {
        return switch (store.find(request.key())) {
            case Lookup.NotFound<IdempotencyRecord> ignored -> new Verdict.New();
            case Lookup.Found<IdempotencyRecord>(var stored) -> stored.fingerprint().equals(request.fingerprint())
                    ? new Verdict.Repeated(currentIncident(stored))
                    : new Verdict.KeyReused();
        };
    }

    private Incident currentIncident(IdempotencyRecord stored) {
        return switch (reader.findById(stored.incidentId())) {
            case Lookup.Found<Incident>(var incident) -> incident;
            case Lookup.NotFound<Incident> ignored -> throw new IllegalStateException(
                    "Idempotency record points to missing incident " + stored.incidentId().value());
        };
    }

    /** Veredicto sobre la petición. */
    public sealed interface Verdict {

        /** Primera vez que se usa la clave. */
        record New() implements Verdict {
        }

        /** Misma petición ya aplicada, con la incidencia en su estado actual. */
        record Repeated(Incident incident) implements Verdict {
        }

        /** La clave pertenece a otra petición. */
        record KeyReused() implements Verdict {
        }
    }
}
