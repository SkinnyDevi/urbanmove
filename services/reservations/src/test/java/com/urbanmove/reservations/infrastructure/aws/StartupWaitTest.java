package com.urbanmove.reservations.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;

/** Tests unitarios de StartupWait: reintentos ante fallos transitorios y fallo al agotar el plazo. */
final class StartupWaitTest {

    @Test
    void retriesTransientSdkClientExceptionsUntilProbeSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        StartupWait.untilAnswers(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw SdkClientException.create("Connection refused");
            }
        }, Duration.ofSeconds(30), sleeps::add);

        assertEquals(3, attempts.get());
        assertEquals(2, sleeps.size());
        assertTrue(sleeps.stream().allMatch(delay -> delay >= 250));
    }

    @Test
    void failsWithLastExceptionOnceDeadlineIsReached() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        assertThrows(
                SdkClientException.class,
                () -> StartupWait.untilAnswers(
                        () -> {
                            attempts.incrementAndGet();
                            throw SdkClientException.create("Still unreachable");
                        },
                        Duration.ofMillis(1_000),
                        sleeps::add));

        assertTrue(attempts.get() >= 2);
        assertTrue(sleeps.stream().mapToLong(Long::longValue).sum() >= 1_000);
    }
}
