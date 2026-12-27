package com.urbanmove.reservationexpiration.architecture.model.expiration;

import java.util.UUID;

/** Resumen acumulado de una ejecución del barrido de expiración de reservas. */
public record ExpirationRunSummary(
        UUID batchCorrelationId,
        int totalExpired,
        int batchesProcessed,
        boolean hasMore,
        int totalAttempts) {

    public ExpirationRunSummary {
        if (totalExpired < 0) {
            throw new IllegalArgumentException("totalExpired must be >= 0");
        }
        if (batchesProcessed < 0) {
            throw new IllegalArgumentException("batchesProcessed must be >= 0");
        }
        if (totalAttempts < 0) {
            throw new IllegalArgumentException("totalAttempts must be >= 0");
        }
    }
}
