package com.urbanmove.incidents.infrastructure.out.availability;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongUnaryOperator;

/** Llamadas que caben en una consulta, con espera exponencial y jitter, dentro de un plazo total. */
public record LookupRetries(int maxCalls, Duration baseDelay, Duration totalTime, LongUnaryOperator jitter) {

    public LookupRetries {
        if (maxCalls < 1) {
            throw new IllegalArgumentException("maxCalls must be >= 1");
        }
        if (!baseDelay.isPositive() || !totalTime.isPositive()) {
            throw new IllegalArgumentException("baseDelay and totalTime must be > 0");
        }
    }

    public static LookupRetries standard() {
        return new LookupRetries(
                3, Duration.ofMillis(100), Duration.ofSeconds(5), LookupRetries::anyDelayUpTo);
    }

    /** `jitter` recibe la espera máxima en ms y devuelve un valor entre 0 y ese máximo. */
    Duration pauseAfter(int failedCall) {
        Duration longest = baseDelay.multipliedBy(1L << (failedCall - 1));
        return Duration.ofMillis(jitter.applyAsLong(longest.toMillis()));
    }

    private static long anyDelayUpTo(long longest) {
        return ThreadLocalRandom.current().nextLong(longest + 1);
    }
}
