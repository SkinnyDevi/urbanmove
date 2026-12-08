package com.urbanmove.reservationexpiration.architecture.model.expiration;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Resultado de un lote de expiración devuelto por el servicio reservations. */
public record ExpirationBatch(
        int expiredCount,
        List<String> reservationIds,
        boolean hasMore,
        Instant processedAt) {

    private static final Pattern RESERVATION_ID_PATTERN = Pattern.compile("^res-[a-z0-9-]+$");

    public ExpirationBatch {
        if (expiredCount < 0) {
            throw new IllegalArgumentException("expiredCount must be >= 0");
        }
        reservationIds = List.copyOf(reservationIds);
        if (expiredCount != reservationIds.size()) {
            throw new IllegalArgumentException(
                    "expiredCount (" + expiredCount + ") must match reservationIds size (" + reservationIds.size() + ")");
        }
        Set<String> seen = new HashSet<>(reservationIds.size());
        for (String id : reservationIds) {
            if (!RESERVATION_ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("Invalid reservationId in batch: " + id);
            }
            if (!seen.add(id)) {
                throw new IllegalArgumentException("Duplicate reservationId in batch: " + id);
            }
        }
    }
}
