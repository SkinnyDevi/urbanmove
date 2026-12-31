package com.urbanmove.incidents.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;

/** Cuándo se repite la primera llamada a AWS y cuándo se abandona. */
class StartupWaitTest {

    private static final SdkException UNREACHABLE = SdkClientException.create("refused");
    private static final Duration FIRST = Duration.ofMillis(20);
    private static final Duration LONGEST = Duration.ofMillis(50);

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(StartupWait.class.getPackage());

    private final Queue<SdkException> failures = new ArrayDeque<>();
    private final List<Long> longestPauses = new ArrayList<>();
    private int calls;

    @ParameterizedTest
    @MethodSource("temporaryFailures")
    void aTemporaryFailureIsRetried(SdkException failure) {
        failures.addAll(List.of(failure, failure));
        waitFor(Duration.ofMinutes(1)).untilItSucceeds(this::call);
        assertEquals(3, calls);
        assertEquals(2, logs.all().size());
    }

    private static Stream<SdkException> temporaryFailures() {
        return Stream.of(UNREACHABLE, reply(500, "Internal"), reply(503, "Busy"), reply(400, "ThrottlingException"));
    }

    @Test
    void aRejectionIsNotRetried() {
        SdkException rejection = reply(400, "UnrecognizedClientException");
        failures.add(rejection);
        assertSame(rejection, assertThrows(SdkException.class, () -> waitFor(LONGEST).untilItSucceeds(this::call)));
        assertEquals(1, calls);
    }

    @Test
    void thePausesDoubleUpToTheLongest() {
        failures.addAll(Collections.nCopies(4, UNREACHABLE));
        waitFor(Duration.ofMinutes(1)).untilItSucceeds(this::call);
        assertEquals(List.of(20L, 40L, 50L, 50L), longestPauses);
    }

    @Test
    void theLastFailureIsThrownWhenTheTimeRunsOut() {
        failures.addAll(Collections.nCopies(10_000, UNREACHABLE));
        Duration limit = Duration.ofMillis(300);
        long start = System.nanoTime();
        SdkException thrown =
                assertThrows(SdkException.class, () -> waitFor(limit).untilItSucceeds(this::call));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertSame(UNREACHABLE, thrown);
        assertTrue(elapsed.compareTo(limit) >= 0, elapsed::toString);
        assertTrue(elapsed.compareTo(limit.plusSeconds(1)) < 0, elapsed::toString);
    }

    @Test
    void anInterruptionStopsTheWaitAndKeepsTheFlag() {
        failures.add(UNREACHABLE);
        Thread.currentThread().interrupt();
        assertThrows(IllegalStateException.class, () -> waitFor(LONGEST).untilItSucceeds(this::call));
        assertTrue(Thread.interrupted());
        assertEquals(1, calls);
    }

    @Test
    void theStandardWaitIsTwoMinutesWithRandomPauses() {
        StartupWait standard = StartupWait.standard();
        assertEquals(Duration.ofMinutes(2), standard.limit());
        assertEquals(List.of(Duration.ofMillis(500), Duration.ofSeconds(5)),
                List.of(standard.firstPause(), standard.longestPause()));
        List<Long> pauses = Stream.generate(() -> standard.jitter().applyAsLong(3)).limit(1_000).distinct().toList();
        assertEquals(List.of(0L, 1L, 2L, 3L), pauses.stream().sorted().toList());
    }

    private StartupWait waitFor(Duration limit) {
        return new StartupWait(limit, FIRST, LONGEST, longest -> {
            longestPauses.add(longest);
            return longest;
        });
    }

    private void call() {
        calls++;
        if (!failures.isEmpty()) {
            throw failures.remove();
        }
    }

    private static SdkException reply(int status, String code) {
        return (SdkException) DynamoDbException.builder()
                .statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(code).build())
                .build();
    }
}
