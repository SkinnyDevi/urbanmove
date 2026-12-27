package com.urbanmove.reservations.architecture.ports.out.persistence;

import java.time.Instant;
import java.util.UUID;

/** Puerto de salida de control de consumidor idempotente (`PROCESSED#<eventId>`). */
public interface ProcessedEvents {

    boolean exists(UUID eventId);

    MarkOutcome markProcessed(UUID eventId, String eventType, Instant processedAt);

    /** Resultado de registrar un evento como procesado de forma condicional. */
    enum MarkOutcome {
        MARKED,
        DUPLICATE
    }
}
