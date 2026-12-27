package com.urbanmove.profiles.architecture.ports.out.persistence;

import java.time.Instant;
import java.util.UUID;

/** Puerto de salida del registro idempotente de eventos procesados por eventId. */
public interface ProcessedEvents {

    boolean exists(UUID eventId);

    MarkOutcome markProcessed(UUID eventId, Instant processedAt);

    /** Resultado de registrar un evento en el almacén idempotente. */
    enum MarkOutcome {
        MARKED,
        DUPLICATE
    }
}
