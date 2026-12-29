package com.urbanmove.incidents.infrastructure.in.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.ObservedThread;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/** Cierre del planificador con un relé en marcha y más relés vencidos. */
class RelaySchedulerClosingTest {

    private static final Duration PAUSE = Duration.ofMillis(1);
    private static final Duration LONG_WAIT = Duration.ofSeconds(30);
    private static final Duration SHORT_WAIT = Duration.ofMillis(300);

    private final CountDownLatch sending = new CountDownLatch(1);
    private final CountDownLatch replied = new CountDownLatch(1);
    private final AtomicBoolean interrupted = new AtomicBoolean();
    private final ScriptedRelays relays = new ScriptedRelays(untilReplied());

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(RelayScheduler.class.getPackage());

    @Test
    void theRelayInProgressEndsNormallyAndNoOtherStarts() throws Exception {
        RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(PAUSE, LONG_WAIT));
        sending.await();
        Thread closer = Thread.ofPlatform().start(scheduler::close);
        new ObservedThread(closer).awaitTimedWait();
        replied.countDown();
        assertTrue(closer.join(Duration.ofSeconds(10)));
        relays.await(1);
        assertEquals(1, relays.started());
        assertFalse(interrupted.get());
        assertEquals(Level.DEBUG, logs.next().getLevel());
        assertEquals(1, logs.all().size());
    }

    @Test
    void aStuckRelayIsInterruptedWhenTheWaitEnds() throws Exception {
        RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(PAUSE, SHORT_WAIT));
        sending.await();
        long start = System.nanoTime();
        scheduler.close();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(elapsed.compareTo(SHORT_WAIT) >= 0, elapsed::toString);
        assertTrue(elapsed.compareTo(SHORT_WAIT.plusSeconds(3)) < 0, elapsed::toString);
        relays.await(1);
        assertTrue(interrupted.get());
        assertEquals(Level.WARN, logs.next().getLevel());
        assertEquals(1, relays.started());
    }

    @Test
    void closingFromAnInterruptedThreadDoesNotWaitAndKeepsTheFlag() throws Exception {
        RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(PAUSE, LONG_WAIT));
        sending.await();
        Thread.currentThread().interrupt();
        scheduler.close();
        assertTrue(Thread.interrupted());
        relays.await(1);
        assertTrue(interrupted.get());
    }

    /** Hay siempre un relé vencido, y cada envío dura hasta que el test responde o se interrumpe. */
    private IntPredicate untilReplied() {
        return call -> {
            sending.countDown();
            try {
                return replied.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException closing) {
                interrupted.set(true);
                return true;
            }
        };
    }
}
