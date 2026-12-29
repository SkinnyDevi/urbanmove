package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.unit.Rivals;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Caídas y respuestas tardías con llamadas HTTP reales: siempre una sola orden y la misma clave. */
class HttpRelayRacesTest extends HttpRelayScenario {

    private static final MaintenanceOrderId ORDER = new MaintenanceOrderId("mnt-1");

    private Duration timeout = TimedHttpClient.MAX_TIMEOUT;

    @Override
    MaintenanceOrders orders() {
        return ordersWithin(timeout);
    }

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
