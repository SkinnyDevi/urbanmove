package com.urbanmove.analyticsingestion.application.port;

import java.time.Instant;
import java.util.UUID;

/** Puerto de deduplicación idempotente por eventId (AGENTS.md 5.5). */
public interface ProcessedEventStore {
    /** Intenta reclamar el eventId; devuelve false si ya fue procesado anteriormente. */
    boolean tryClaim(UUID eventId, String correlationId, Instant claimedAt);

    /** Libera el claim si falla la escritura aguas abajo antes de completar la ingesta. */
    void releaseClaim(UUID eventId);
}
