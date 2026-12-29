package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.USER_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.VALID_REPORT;
import static com.urbanmove.incidents.integration.HttpRelayScenario.awaitOpen;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.infrastructure.http.ListeningPort;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Cierre del servicio con trabajo en curso. */
class GracefulShutdownTest extends ServiceScenario {

    private final CountDownLatch relayReceived = new CountDownLatch(1);
    private final CountDownLatch lookupReceived = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    @Test
    void theRequestAndTheRelayInProgressBothFinish() throws Exception {
        int port = application.port();
        maintenance.beforeReplying(() -> hold(relayReceived));
        String relayed = report();
        awaitOpen(relayReceived);
        beforeVehicles.add(() -> hold(lookupReceived));
        CompletableFuture<JsonNode> request = CompletableFuture.supplyAsync(
                () -> send(201, Call.post("/incidents", VALID_REPORT).as(USER_TOKEN)));
        awaitOpen(lookupReceived);

        Thread closing = Thread.ofPlatform().start(application::close);
        new ListeningPort(port).awaitClosed();
        assertFalse(request.isDone());
        assertTrue(closing.isAlive());
        released.countDown();
        String created = request.get(10, TimeUnit.SECONDS).path("incidentId").asText();
        assertTrue(closing.join(Duration.ofSeconds(8)));

        PersistencePorts ports = table.ports(Clock.systemUTC());
        assertInstanceOf(Queued.class, ports.stored(new IncidentId(created)).relay());
        String relayedId = relayed.substring("/incidents/".length());
        assertInstanceOf(Linked.class, ports.stored(new IncidentId(relayedId)).relay());
        assertEquals("Service stopped", logs.all().getLast().getFormattedMessage());
        assertTrue(logs.all().stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
    }

    @Test
    void closingTwiceIsHarmless() {
        application.close();
        application.close();
        assertTrue(logs.all().stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
    }

    private void hold(CountDownLatch received) {
        received.countDown();
        awaitOpen(released);
    }
}
