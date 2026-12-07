package com.urbanmove.identity.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;

final class StartupWaitTest {

    @Test
    void retriesTransientSdkClientExceptionUntilProbeAnswers() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        StartupWait.untilAnswers(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw SdkClientException.create("Connection refused");
            }
        }, Duration.ofSeconds(10), sleeps::add);

        assertEquals(3, attempts.get());
        assertEquals(2, sleeps.size());
        assertTrue(sleeps.stream().allMatch(ms -> ms > 0));
    }

    @Test
    void failsWithSdkClientExceptionAfterMaxWaitDeadline() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        assertThrows(SdkClientException.class, () -> StartupWait.untilAnswers(() -> {
            attempts.incrementAndGet();
            throw SdkClientException.create("Still unreachable");
        }, Duration.ofMillis(1_000), sleeps::add));

        assertTrue(attempts.get() >= 2);
        long totalSlept = sleeps.stream().mapToLong(Long::longValue).sum();
        assertTrue(totalSlept >= 1_000L);
    }
}
