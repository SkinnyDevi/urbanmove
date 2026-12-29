package com.urbanmove.incidents.infrastructure.in.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.infrastructure.in.scheduling.ScriptedRelays.Call;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/** Ritmo y tamaño de los barridos, y continuidad después de un error. */
class RelaySchedulerTest {

    private static final Duration PAUSE = Duration.ofMillis(200);
    private static final SweepTiming TIMING = new SweepTiming(PAUSE, Duration.ofSeconds(5));
    private static final SweepTiming ONE_SWEEP = new SweepTiming(Duration.ofHours(1), Duration.ofSeconds(5));

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(RelayScheduler.class.getPackage());

    @Test
    void aSweepRelaysAtMostTenOneByOne() throws Exception {
        ScriptedRelays relays = new ScriptedRelays(call -> true);
        try (RelayScheduler ignored = RelayScheduler.start(relays, ONE_SWEEP)) {
            relays.awaitEndOfSweep();
            assertEquals(10, relays.started());
            assertTrue(relays.await(9).stream().allMatch(call -> call.limit() == 1));
        }
    }

    @Test
    void aSweepEndsWhenNothingIsDue() throws Exception {
        ScriptedRelays relays = new ScriptedRelays(call -> call < 3);
        try (RelayScheduler ignored = RelayScheduler.start(relays, ONE_SWEEP)) {
            relays.awaitEndOfSweep();
            assertEquals(3, relays.started());
        }
    }

    @Test
    void thePauseStartsWhenTheSweepEnds() throws Exception {
        ScriptedRelays relays = new ScriptedRelays(call -> {
            waitFor(PAUSE.multipliedBy(2));
            return false;
        });
        try (RelayScheduler ignored = RelayScheduler.start(relays, TIMING)) {
            assertPausesBetween(relays.await(3));
        }
    }

    @Test
    void anUnexpectedErrorIsLoggedAndEndsOnlyItsSweep() throws Exception {
        RuntimeException exception = new IllegalStateException("unexpected");
        Error error = new StackOverflowError();
        ScriptedRelays relays = new ScriptedRelays(call -> switch (call) {
            case 1 -> throw exception;
            case 2 -> throw error;
            default -> false;
        });
        try (RelayScheduler ignored = RelayScheduler.start(relays, TIMING)) {
            assertPausesBetween(relays.await(3));
        }
        for (Throwable failure : List.of(exception, error)) {
            ILoggingEvent event = logs.next();
            assertEquals(Level.ERROR, event.getLevel());
            assertSame(failure, ((ThrowableProxy) event.getThrowableProxy()).getThrowable());
        }
    }

    @Test
    void theStandardTimingIsFiveSecondsAndEightToClose() {
        assertEquals(new SweepTiming(Duration.ofSeconds(5), Duration.ofSeconds(8)), SweepTiming.standard());
        assertThrows(IllegalArgumentException.class, () -> new SweepTiming(Duration.ZERO, PAUSE));
        assertThrows(IllegalArgumentException.class, () -> new SweepTiming(PAUSE, Duration.ZERO));
    }

    private static void assertPausesBetween(List<Call> calls) {
        for (int next = 1; next < calls.size(); next++) {
            assertTrue(calls.get(next).start() - calls.get(next - 1).end() >= PAUSE.toNanos());
        }
    }

    private static void waitFor(Duration duration) {
        try {
            new CountDownLatch(1).await(duration.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        }
    }
}
