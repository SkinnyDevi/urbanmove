package com.urbanmove.datamartsbuilder.architecture.ports.out.projection;

import java.time.Instant;

/** Puerto de idempotencia de consumo en datamarts-builder (AGENTS.md §5.5). */
public interface ProcessedEventStore {

    /**
     * Registra el eventId si no existía previamente.
     *
     * @return true si el evento es nuevo; false si es duplicado.
     */
    boolean markIfNew(String eventId, String correlationId, Instant processedAt);
}
