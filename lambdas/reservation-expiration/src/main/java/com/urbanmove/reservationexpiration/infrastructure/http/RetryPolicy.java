package com.urbanmove.reservationexpiration.infrastructure.http;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongUnaryOperator;

/** Reintentos con espera exponencial y jitter completo (AGENTS.md 6.4). */
public final class RetryPolicy {

    public static final Duration DEFAULT_BASE_DELAY = Duration.ofMillis(200);
    public static final Duration DEFAULT_MAX_DELAY = Duration.ofSeconds(2);

    private final int maxAttempts;
    private final Duration baseDelay;
    private final Duration maxDelay;
    private final LongUnaryOperator jitter;

    public RetryPolicy(int maxAttempts, Duration baseDelay, Duration maxDelay, LongUnaryOperator jitter) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        this.maxAttempts = maxAttempts;
        this.baseDelay = Objects.requireNonNull(baseDelay, "baseDelay");
        this.maxDelay = Objects.requireNonNull(maxDelay, "maxDelay");
        this.jitter = Objects.requireNonNull(jitter, "jitter");
        if (this.baseDelay.isZero() || this.baseDelay.isNegative()) {
            throw new IllegalArgumentException("baseDelay must be > 0");
        }
        if (this.maxDelay.isZero() || this.maxDelay.isNegative()) {
            throw new IllegalArgumentException("maxDelay must be > 0");
        }
        if (this.maxDelay.compareTo(this.baseDelay) < 0) {
            throw new IllegalArgumentException("maxDelay must be >= baseDelay");
        }
    }

    public static RetryPolicy withRandomJitter(int maxAttempts) {
        return new RetryPolicy(
                maxAttempts,
                DEFAULT_BASE_DELAY,
                DEFAULT_MAX_DELAY,
                bound -> ThreadLocalRandom.current().nextLong(bound + 1));
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    public Duration baseDelay() {
        return baseDelay;
    }

    public Duration maxDelay() {
        return maxDelay;
    }

    public Duration maxDelayAfter(int failedAttempt) {
        long exponential = baseDelay.toMillis() << Math.min(Math.max(failedAttempt - 1, 0), 20);
        long capped = Math.min(maxDelay.toMillis(), exponential);
        return Duration.ofMillis(capped);
    }

    public Duration maxTotalWait() {
        long totalMs = 0L;
        for (int attempt = 1; attempt < maxAttempts; attempt++) {
            totalMs += maxDelayAfter(attempt).toMillis();
        }
        return Duration.ofMillis(totalMs);
    }

    public Duration worstCaseBatchDuration(Duration httpTimeout) {
        return httpTimeout.multipliedBy(maxAttempts).plus(maxTotalWait());
    }

    public static Duration worstCaseBatchDuration(int maxAttempts, Duration httpTimeout) {
        return withRandomJitter(maxAttempts).worstCaseBatchDuration(httpTimeout);
    }

    public Duration delayAfter(int failedAttempt) {
        long capped = maxDelayAfter(failedAttempt).toMillis();
        return Duration.ofMillis(jitter.applyAsLong(capped));
    }
}
