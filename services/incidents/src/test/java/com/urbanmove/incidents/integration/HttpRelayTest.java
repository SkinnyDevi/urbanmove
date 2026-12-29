package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Qué queda guardado y registrado según lo que contesta `maintenance`. */
class HttpRelayTest extends HttpRelayScenario {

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
