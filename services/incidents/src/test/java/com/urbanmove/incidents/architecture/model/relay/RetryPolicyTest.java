package com.urbanmove.incidents.architecture.model.relay;

import static com.urbanmove.incidents.IncidentSamples.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Esperas, tope y presupuesto de `RetryPolicy`. */
class RetryPolicyTest {

    private static final LongUnaryOperator LONGEST = longest -> longest;
    private static final Duration SECOND = Duration.ofSeconds(1);

    @ParameterizedTest
    @CsvSource({"1, 30", "2, 60", "3, 120", "4, 240", "5, 300", "6, 300", "1000, 300"})
    void theLongestWaitDoublesUpToFiveMinutes(int failedAttempt, long seconds) {
        assertEquals(T0.plusSeconds(seconds), RetryPolicy.standard(LONGEST).retryAt(failedAttempt, T0));
    }

    @Test
    void theJitterChoosesTheWholeWait() {
        assertEquals(T0, RetryPolicy.standard(longest -> 0).retryAt(3, T0));
        assertEquals(T0.plusMillis(30_000), RetryPolicy.standard(longest -> longest / 4).retryAt(3, T0));
    }

    @Test
    void theStandardPolicyAllowsFiveAttemptsWithAThirtySecondLease() {
        RetryPolicy policy = RetryPolicy.standard(LONGEST);
        assertFalse(policy.isExhaustedAfter(4));
        assertTrue(policy.isExhaustedAfter(5));
        assertEquals(T0.plusSeconds(30), policy.leaseFrom(T0));
    }

    @Test
    void impossiblePoliciesAreRejected() {
        assertInvalid(0, SECOND, SECOND, SECOND);
        assertInvalid(1, Duration.ZERO, SECOND, SECOND);
        assertInvalid(1, SECOND, Duration.ofMillis(999), SECOND);
        assertInvalid(1, SECOND, SECOND, Duration.ZERO);
    }

    private static void assertInvalid(int maxAttempts, Duration baseDelay, Duration maxDelay, Duration lease) {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RetryPolicy(maxAttempts, baseDelay, maxDelay, lease, LONGEST));
    }
}
