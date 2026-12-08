package com.urbanmove.reservationexpiration.architecture.model.expiration;

import java.time.Instant;
import java.util.List;

/** Resultado de un lote de expiración devuelto por el servicio reservations. */
public record ExpirationBatch(
        int expiredCount,
        List<String> reservationIds,
        boolean hasMore,
        Instant processedAt) {

    public ExpirationBatch {
        if (expiredCount < 0) {
            throw new IllegalArgumentException("expiredCount must be >= 0");
        }
        reservationIds = List.copyOf(reservationIds);
    }
}
