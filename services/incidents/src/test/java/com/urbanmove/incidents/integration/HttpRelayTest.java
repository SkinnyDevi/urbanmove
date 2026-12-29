package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.in.scheduling.ObservedThread;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.unit.Rivals;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** El relé por HTTP: qué deja guardado cada respuesta, las caídas y los planificadores reales. */
class HttpRelayTest extends HttpRelayScenario {

    /** Qué queda guardado y registrado según lo que contesta `maintenance`. */
    @Nested
    class Replies {

        @BeforeEach
        void reportABreakdown() {
            report(IncidentType.WithOrder.BREAKDOWN);
        }

        @Test
        void theActiveOrderOfTheReplyIsLinked() {
            http.replyWith(MaintenanceReplies.activeOrderExists(ORDER_ID.value()));
            sweep();
            assertEquals(new Linked(ORDER_ID, 1), stored().relay());
            assertEquals(1, http.requests().size());
        }

        @Test
        void anUnidentifiedActiveOrderIsSearchedAndLinked() {
            http.replyWith(MaintenanceReplies.unidentifiedActiveOrder(), MaintenanceReplies.found(ORDER_ID.value()));
            sweep();
            assertEquals(new Linked(ORDER_ID, 1), stored().relay());
            assertEquals(List.of("POST", "GET"), http.requests().stream().map(request -> request.method()).toList());
        }

        @Test
        void anActiveOrderClosedBeforeTheSearchIsRequestedAgain() {
            http.replyWith(MaintenanceReplies.unidentifiedActiveOrder(), MaintenanceReplies.found());
            sweep();
            RelayError closed = new RelayError("The active maintenance order was closed before it could be identified");
            assertEquals(new Waiting(1, closed, clock.instant().plusSeconds(30)), stored().relay());
            clock.advance(Duration.ofSeconds(30));
            sweep();
            assertEquals(2, stored().relay().attempts());
            assertEquals(1, http.createdOrders());
        }

        @Test
        void aRefusalFailsAtOnceWithAnErrorLog() throws Exception {
            http.replyWith(MaintenanceReplies.problem(403, "/problems/forbidden"));
            try (RelayScheduler ignored = startScheduler(Duration.ofSeconds(20))) {
                ILoggingEvent event = logs.next();
                String error = "maintenance refused the request: HTTP 403 /problems/forbidden";
                assertEquals(Level.ERROR, event.getLevel());
                assertEquals(
                        Map.of("incidentId", INCIDENT_ID.value(), "attempts", 1, "error", error),
                        CapturedLogs.fieldsOf(event));
                assertEquals(CORRELATION_ID.toString(), event.getMDCPropertyMap().get("correlationId"));
                assertEquals(new MaintenanceRelay.Failed(1, new RelayError(error)), stored().relay());
            }
            assertEquals(1, http.requests().size());
        }

        @Test
        void theFifthTransientFailureIsTheLast() {
            http.replyWith(
                    StubReply.of(503, ""), StubReply.of(429, ""), StubReply.of(408, ""), StubReply.of(200, "{}"),
                    StubReply.of(500, ""));
            for (long wait : new long[] {30, 60, 120, 240}) {
                assertEquals(1, sweep().size());
                clock.advance(Duration.ofSeconds(wait).minusNanos(1));
                assertEquals(List.of(), sweep());
                clock.advance(Duration.ofNanos(1));
            }
            RelayError error = new RelayError("maintenance failed internally");
            assertEquals(List.of(new RelayOutcome.Failed(INCIDENT_ID, CORRELATION_ID, 5, error)), sweep());
            assertEquals(new MaintenanceRelay.Failed(5, error), stored().relay());
            clock.advance(Duration.ofDays(1));
            assertEquals(List.of(), sweep());
            assertEquals(5, http.requests().size());
            assertEquals(1, Set.copyOf(http.usedKeys()).size());
        }
    }

    /** Caídas y respuestas tardías con llamadas HTTP reales: siempre una sola orden y la misma clave. */
    @Nested
    class Races {

        private static final MaintenanceOrderId ORDER = new MaintenanceOrderId("mnt-1");

        @BeforeEach
        void reportABreakdown() {
            report(IncidentType.WithOrder.BREAKDOWN);
        }

        @Test
        void aCrashBeforeStoringTheResultLinksTheSameOrderLater() {
            Rivals rivals = new Rivals();
            rivals.add(() -> { });
            rivals.add(() -> {
                throw new IllegalStateException("process crashed");
            });
            assertThrows(UnexpectedRelayException.class, () -> sweep(new InterruptedWrites(ports, rivals)));
            assertEquals(new Sending(1, clock.instant().plus(LEASE), Optional.empty()), stored().relay());
            clock.advance(LEASE);
            sweep();
            assertLinkedInTheSecondAttempt();
        }

        @Test
        void aReplyAfterTheTimeoutIsNotLost() {
            timeout = Duration.ofSeconds(1);
            CountDownLatch abandoned = new CountDownLatch(1);
            http.beforeReplying(() -> awaitOpen(abandoned));
            sweep();
            abandoned.countDown();
            RelayError unreachable = new RelayError("maintenance is unreachable");
            assertEquals(new Waiting(1, unreachable, clock.instant().plusSeconds(30)), stored().relay());
            timeout = TimedHttpClient.MAX_TIMEOUT;
            clock.advance(Duration.ofSeconds(30));
            sweep();
            assertLinkedInTheSecondAttempt();
        }

        @Test
        void aReplyAfterTheLeaseDoesNotChangeWhatAnotherInstanceStored() {
            http.beforeReplying(() -> {
                clock.advance(LEASE);
                assertInstanceOf(RelayOutcome.Linked.class, sweep().getFirst());
            });
            DeliveryResult late = new DeliveryResult.OrderObtained(ORDER);
            assertEquals(List.of(new RelayOutcome.Superseded(INCIDENT_ID, CORRELATION_ID, 1, late)), sweep());
            assertLinkedInTheSecondAttempt();
        }

        private void assertLinkedInTheSecondAttempt() {
            assertEquals(new MaintenanceRelay.Linked(ORDER, 2), stored().relay());
            assertEquals(1, http.createdOrders());
            assertEquals(2, http.usedKeys().size());
            assertEquals(1, Set.copyOf(http.usedKeys()).size());
        }
    }

    /** Planificadores reales sobre DynamoDB y HTTP: varios a la vez y cierre con un envío en curso. */
    @Nested
    class Scheduling {

        private static final int RELAYS = 12;

        private final CountDownLatch received = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        @Test
        void twoSchedulersAtOnceSendEachRelayOnce() throws Exception {
            List<IncidentId> ids = new ArrayList<>();
            for (int number = 1; number <= RELAYS; number++) {
                ids.add(queue(number));
            }
            CyclicBarrier bothHaveRead = new CyclicBarrier(2);
            try (RelayScheduler first = startTogether(bothHaveRead);
                    RelayScheduler second = startTogether(bothHaveRead)) {
                awaitLinked(RELAYS);
            }
            assertTrue(logs.all().stream().anyMatch(event -> event.getLevel() == Level.DEBUG));
            ids.forEach(id -> assertEquals(1, assertInstanceOf(Linked.class, ports.stored(id).relay()).attempts()));
            assertEquals(RELAYS, http.usedKeys().size());
            assertEquals(RELAYS, Set.copyOf(http.usedKeys()).size());
        }

        @Test
        void closingStoresTheRelayInProgressAndLeavesTheOthersQueued() throws Exception {
            IncidentId inProgress = queue(1);
            IncidentId waiting = queue(2);
            holdNextReply();
            RelayScheduler scheduler = startScheduler(Duration.ofSeconds(20));
            awaitOpen(received);
            Thread closer = Thread.ofPlatform().start(scheduler::close);
            new ObservedThread(closer).awaitTimedWait();
            released.countDown();
            assertTrue(closer.join(Duration.ofSeconds(20)));
            assertInstanceOf(Linked.class, ports.stored(inProgress).relay());
            assertInstanceOf(Queued.class, ports.stored(waiting).relay());
            assertEquals(1, http.requests().size());
        }

        @Test
        void closingWithAStuckRelayEndsInTimeAndItIsSentAgainLater() throws Exception {
            IncidentId stuck = queue(1);
            holdNextReply();
            RelayScheduler scheduler = startScheduler(Duration.ofMillis(300));
            awaitOpen(received);
            long start = System.nanoTime();
            scheduler.close();
            assertTrue(System.nanoTime() - start < Duration.ofSeconds(2).toNanos());
            released.countDown();
            assertEquals(Level.WARN, logs.next().getLevel());
            assertEquals(Level.ERROR, logs.next().getLevel());
            clock.advance(LEASE);
            sweep();
            assertEquals(2, assertInstanceOf(Linked.class, ports.stored(stuck).relay()).attempts());
            assertEquals(1, http.createdOrders());
        }

        /** `maintenance` crea la orden, pero no contesta hasta que el test lo permite. */
        private void holdNextReply() {
            http.beforeReplying(() -> {
                received.countDown();
                awaitOpen(released);
            });
        }

        private RelayScheduler startTogether(CyclicBarrier bothHaveRead) {
            return RelayScheduler.start(
                    relayingFrom(new FirstReadTogether(ports.queue(), bothHaveRead)),
                    new SweepTiming(Duration.ofMillis(20), Duration.ofSeconds(20)));
        }

        private void awaitLinked(int count) throws InterruptedException {
            int linked = 0;
            while (linked < count) {
                if (logs.next().getLevel() == Level.INFO) {
                    linked++;
                }
            }
        }
    }

    /** Cola real que, solo en su primera lectura, espera a que todas las instancias hayan leído el mismo relé. */
    private record FirstReadTogether(RelayQueue queue, CyclicBarrier everyoneHasRead, AtomicBoolean waited)
            implements RelayQueue {

        FirstReadTogether(RelayQueue queue, CyclicBarrier everyoneHasRead) {
            this(queue, everyoneHasRead, new AtomicBoolean());
        }

        @Override
        public List<Incident> findDue(Instant now, int limit) {
            List<Incident> due = queue.findDue(now, limit);
            if (waited.compareAndSet(false, true)) {
                waitForEveryone();
            }
            return due;
        }

        @Override
        public SaveResult save(Incident incident, long expectedVersion) {
            return queue.save(incident, expectedVersion);
        }

        private void waitForEveryone() {
            try {
                everyoneHasRead.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
                throw new AssertionError("Not every instance read the queue", failure);
            }
        }
    }
}
