package com.urbanmove.availability.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkServiceException;

/** StartupWait reintenta mientras DynamoDB no responde y se rinde al pasar el tiempo máximo. */
class StartupWaitTest {
    private static final SdkClientException UNREACHABLE = SdkClientException.create("localstack: unknown host");

    @Test
    void retriesUntilDynamoDbAnswers() {
        AtomicInteger calls = new AtomicInteger();
        List<Long> pauses = new ArrayList<>();

        StartupWait.untilAnswers(() -> {
            if (calls.incrementAndGet() < 4) {
                throw UNREACHABLE;
            }
        }, Duration.ofMinutes(2), pauses::add);

        assertEquals(4, calls.get());
        assertEquals(3, pauses.size());
        assertTrue(pauses.get(0) >= 250 && pauses.get(0) <= 500);
        assertTrue(pauses.get(2) >= 1_000 && pauses.get(2) <= 2_000);
    }

    @Test
    void givesUpAfterTheMaximumWait() {
        List<Long> pauses = new ArrayList<>();

        assertThrows(SdkClientException.class,
                () -> StartupWait.untilAnswers(() -> { throw UNREACHABLE; }, Duration.ofSeconds(20), pauses::add));
        long waited = pauses.stream().mapToLong(Long::longValue).sum();
        assertTrue(waited >= 20_000 && waited < 25_000);
        assertTrue(pauses.stream().allMatch(p -> p <= 5_000));
    }

    @Test
    void aServiceErrorIsNotRetried() {
        AtomicInteger calls = new AtomicInteger();

        assertThrows(SdkServiceException.class, () -> StartupWait.untilAnswers(() -> {
            calls.incrementAndGet();
            throw SdkServiceException.builder().message("access denied").statusCode(403).build();
        }, Duration.ofMinutes(2), pause -> { }));
        assertEquals(1, calls.get());
    }
}
