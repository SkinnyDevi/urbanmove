package com.urbanmove.reservationexpiration.infrastructure.in.lambda;

import java.util.Objects;
import java.util.UUID;

/** Excepción no comprobada lanzada al fallar el barrido para activar los reintentos asíncronos y la DLQ de AWS Lambda. */
public final class ExpirationSweepFailedException extends RuntimeException {

    private final UUID batchCorrelationId;
    private final int totalExpired;
    private final int batchesProcessed;
    private final int totalAttempts;

    public ExpirationSweepFailedException(
            UUID batchCorrelationId,
            int totalExpired,
            int batchesProcessed,
            int totalAttempts,
            String reason,
            Throwable cause) {
        super(buildMessage(batchCorrelationId, totalExpired, batchesProcessed, totalAttempts, reason), cause);
        this.batchCorrelationId = Objects.requireNonNull(batchCorrelationId, "batchCorrelationId");
        this.totalExpired = totalExpired;
        this.batchesProcessed = batchesProcessed;
        this.totalAttempts = totalAttempts;
    }

    public UUID batchCorrelationId() {
        return batchCorrelationId;
    }

    public int totalExpired() {
        return totalExpired;
    }

    public int batchesProcessed() {
        return batchesProcessed;
    }

    public int totalAttempts() {
        return totalAttempts;
    }

    private static String buildMessage(
            UUID batchCorrelationId,
            int totalExpired,
            int batchesProcessed,
            int totalAttempts,
            String reason) {
        return "Reservation expiration sweep failed (batchCorrelationId=" + batchCorrelationId
                + ", expiredCount=" + totalExpired
                + ", batchesProcessed=" + batchesProcessed
                + ", attempts=" + totalAttempts
                + "): " + reason;
    }
}
