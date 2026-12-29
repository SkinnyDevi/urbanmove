package com.urbanmove.incidents.infrastructure.in.scheduling;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.ObservedThread;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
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
            assertSame(failure, causeOf(event));
        }
    }

    @Test
    void aFailedRelayIsLoggedWithItsIncidentAndEndsOnlyItsSweep() throws Exception {
        Throwable cause = new StackOverflowError();
        ScriptedRelays relays = new ScriptedRelays(call -> {
            if (call == 1) {
                throw new UnexpectedRelayException(INCIDENT_ID, CORRELATION_ID, cause);
            }
            return false;
        });
        try (RelayScheduler ignored = RelayScheduler.start(relays, TIMING)) {
            assertPausesBetween(relays.await(2));
        }
        ILoggingEvent event = logs.next();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals(Map.of("incidentId", "inc-0089"), CapturedLogs.fieldsOf(event));
        assertEquals(CORRELATION_ID.toString(), event.getMDCPropertyMap().get("correlationId"));
        assertSame(cause, causeOf(event));
        assertEquals(1, logs.all().size());
    }

    @Test
    void theStandardTimingIsFiveSecondsAndEightToClose() {
        assertEquals(new SweepTiming(Duration.ofSeconds(5), Duration.ofSeconds(8)), SweepTiming.standard());
        assertThrows(IllegalArgumentException.class, () -> new SweepTiming(Duration.ZERO, PAUSE));
        assertThrows(IllegalArgumentException.class, () -> new SweepTiming(PAUSE, Duration.ZERO));
    }

    private static Throwable causeOf(ILoggingEvent event) {
        return ((ThrowableProxy) event.getThrowableProxy()).getThrowable();
    }

    private static void assertPausesBetween(List<ScriptedRelays.Call> calls) {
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

    /** Cierre del planificador con un relé en marcha y más relés vencidos. */
    @Nested
    class Closing {

        private static final Duration SHORTEST_PAUSE = Duration.ofMillis(1);
        private static final Duration LONG_WAIT = Duration.ofSeconds(30);
        private static final Duration SHORT_WAIT = Duration.ofMillis(300);

        private final CountDownLatch sending = new CountDownLatch(1);
        private final CountDownLatch replied = new CountDownLatch(1);
        private final AtomicBoolean interrupted = new AtomicBoolean();
        private final ScriptedRelays relays = new ScriptedRelays(untilReplied());

        @Test
        void theRelayInProgressEndsNormallyAndNoOtherStarts() throws Exception {
            RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(SHORTEST_PAUSE, LONG_WAIT));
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
            RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(SHORTEST_PAUSE, SHORT_WAIT));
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
            RelayScheduler scheduler = RelayScheduler.start(relays, new SweepTiming(SHORTEST_PAUSE, LONG_WAIT));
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

    /** Caso de uso de prueba: en cada llamada, el guion hace lo que quiera y dice si había un relé vencido. */
    private static final class ScriptedRelays implements RelayPendingIncidents {

        private final IntPredicate script;
        private final List<Call> calls = new CopyOnWriteArrayList<>();
        private final BlockingQueue<Call> unread = new LinkedBlockingQueue<>();
        private volatile int started;
        private volatile Thread worker;

        /** `script` recibe el número de la llamada, desde 1. */
        ScriptedRelays(IntPredicate script) {
            this.script = script;
        }

        @Override
        public void execute(int limit, Consumer<RelayOutcome> onOutcome) {
            worker = Thread.currentThread();
            started++;
            long start = System.nanoTime();
            try {
                if (script.test(started)) {
                    onOutcome.accept(new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID));
                }
            } finally {
                Call call = new Call(limit, start, System.nanoTime());
                calls.add(call);
                unread.add(call);
            }
        }

        int started() {
            return started;
        }

        /** Espera a que el hilo del planificador no tenga nada que hacer hasta el siguiente barrido. */
        void awaitEndOfSweep() throws InterruptedException {
            await(1);
            new ObservedThread(worker).awaitTimedWait();
        }

        /** Las primeras `count` llamadas, cuando ya han terminado. */
        List<Call> await(int count) throws InterruptedException {
            for (int call = 1; call <= count; call++) {
                if (unread.poll(10, TimeUnit.SECONDS) == null) {
                    throw new AssertionError("Expected " + count + " calls but there were only " + calls.size());
                }
            }
            return calls.stream().limit(count).toList();
        }

        /** Límite pedido e instantes, en nanosegundos, en que empezó y terminó una llamada. */
        record Call(int limit, long start, long end) {
        }
    }
}
