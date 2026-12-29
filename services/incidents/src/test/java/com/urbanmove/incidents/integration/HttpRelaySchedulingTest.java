package com.urbanmove.incidents.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import com.urbanmove.incidents.ObservedThread;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import org.junit.jupiter.api.Test;

/** Planificadores reales sobre DynamoDB y HTTP: varios a la vez y cierre con un envío en curso. */
class HttpRelaySchedulingTest extends HttpRelayScenario {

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
        try (RelayScheduler first = startTogether(bothHaveRead); RelayScheduler second = startTogether(bothHaveRead)) {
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
