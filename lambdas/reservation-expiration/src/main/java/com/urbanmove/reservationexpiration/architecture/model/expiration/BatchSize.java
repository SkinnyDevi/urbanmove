package com.urbanmove.reservationexpiration.architecture.model.expiration;

/** Tamaño acotado de lote para POST /reservations/expirations (1..200). */
public record BatchSize(int value) {

    public static final int MIN = 1;
    public static final int MAX = 200;
    public static final BatchSize DEFAULT = new BatchSize(50);

    public BatchSize {
        if (value < MIN || value > MAX) {
            throw new IllegalArgumentException(
                    "maxBatchSize must be between " + MIN + " and " + MAX);
        }
    }
}
