package com.urbanmove.reservationexpiration.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Espera exponencial con tope y jitter. */
class RetryPolicyTest {

    @Test
    void theWaitDoublesUntilTheCap() {
        RetryPolicy policy = new RetryPolicy(5, Duration.ofMillis(200), Duration.ofSeconds(2), bound -> bound);

        assertEquals(200, policy.delayAfter(1).toMillis());
        assertEquals(400, policy.delayAfter(2).toMillis());
        assertEquals(800, policy.delayAfter(3).toMillis());
        assertEquals(2000, policy.delayAfter(5).toMillis(), "nunca más que el tope");
    }

    @Test
    void theJitterKeepsTheWaitBetweenZeroAndTheExponentialValue() {
        RetryPolicy policy = RetryPolicy.withRandomJitter(3);

        for (int i = 0; i < 200; i++) {
            long wait = policy.delayAfter(2).toMillis();
            assertTrue(wait >= 0 && wait <= 400, "fuera de rango: " + wait);
        }
    }

    @Test
    void atLeastOneAttemptAndValidPositiveDurationsB7() {
        assertThrows(IllegalArgumentException.class, () -> RetryPolicy.withRandomJitter(0));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(3, Duration.ZERO, Duration.ofSeconds(1), b -> b));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(3, Duration.ofMillis(-1), Duration.ofSeconds(1), b -> b));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(3, Duration.ofMillis(100), Duration.ZERO, b -> b));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(3, Duration.ofMillis(500), Duration.ofMillis(499), b -> b));

        RetryPolicy policy = new RetryPolicy(3, Duration.ofMillis(200), Duration.ofSeconds(2), b -> b);
        assertEquals(Duration.ofMillis(600), policy.maxTotalWait());
        assertEquals(Duration.ofMillis(9_600), policy.worstCaseBatchDuration(Duration.ofSeconds(3)));
    }
}
