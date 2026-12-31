package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import java.time.Duration;
import java.time.Instant;
import java.util.function.LongUnaryOperator;

/** Presupuesto de intentos del relé, con espera exponencial, jitter completo y lease por intento. */
public record RetryPolicy(
        int maxAttempts, Duration baseDelay, Duration maxDelay, Duration lease, LongUnaryOperator jitter) {

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        if (!baseDelay.isPositive() || !lease.isPositive()) {
            throw new IllegalArgumentException("baseDelay and lease must be > 0");
        }
        if (maxDelay.compareTo(baseDelay) < 0) {
            throw new IllegalArgumentException("maxDelay must be >= baseDelay");
        }
    }

    /** Política del contrato; `jitter` recibe la espera máxima en ms y devuelve un valor entre 0 y ese máximo. */
    public static RetryPolicy standard(LongUnaryOperator jitter) {
        return new RetryPolicy(5, Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofSeconds(30), jitter);
    }

    boolean isExhaustedAfter(int attempts) {
        return attempts >= maxAttempts;
    }

    Instant leaseFrom(Instant now) {
        return now.plus(lease);
    }

    Instant retryAt(int failedAttempt, Instant now) {
        return now.plusMillis(jitter.applyAsLong(longestDelayAfter(failedAttempt).toMillis()));
    }

    private Duration longestDelayAfter(int failedAttempt) {
        Duration delay = baseDelay;
        for (int attempt = 1; attempt < failedAttempt && delay.compareTo(maxDelay) < 0; attempt++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(maxDelay) < 0 ? delay : maxDelay;
    }
}
