package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import java.time.Duration;
import java.time.Instant;

/** Ventana de vigencia del apartado: desde que se reserva hasta que caduca. */
public record ReservationWindow(Instant reservedAt, Instant expiresAt) {

    public ReservationWindow {
        if (expiresAt.isBefore(reservedAt)) {
            throw new IllegalArgumentException("expiresAt must not be before reservedAt");
        }
    }

    public static ReservationWindow startingAt(Instant reservedAt, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        return new ReservationWindow(reservedAt, reservedAt.plus(ttl));
    }

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
