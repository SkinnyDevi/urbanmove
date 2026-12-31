package com.urbanmove.incidents.infrastructure.out.maintenance;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.infrastructure.http.BrokenServer;
import com.urbanmove.incidents.infrastructure.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.infrastructure.out.maintenance.HttpMaintenanceOrdersTest.MaintenanceAdapter;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.MDC;

/** Avisos de las llamadas fallidas a `maintenance`: dicen la causa y nada del contenido. */
class FailedCallLogTest {

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(HttpMaintenanceOrders.class.getPackage());

    @AfterEach
    void clearLogContext() {
        MDC.clear();
    }

    @ParameterizedTest
    @MethodSource("failures")
    void eachFailedCallIsLoggedWithItsStatusOnly(StubReply failure) {
        try (StubServer server = new StubServer(request -> failure)) {
            callBothOperations(server.url());
        }
        assertBothCallsLogged("HTTP " + failure.status());
    }

    @Test
    void aTimeoutIsLoggedWithItsLimit() throws Exception {
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
            callBothOperations(server.url());
        }
        assertBothCallsLogged("no complete reply in 500 ms");
    }

    @Test
    void aRefusedConnectionIsLoggedWithItsCause() throws Exception {
        BrokenServer server = new BrokenServer("", Ending.CUT);
        server.close();
        callBothOperations(server.url());
        assertEquals(2, logs.all().size());
        for (ILoggingEvent event : logs.all()) {
            String reply = String.valueOf(CapturedLogs.fieldsOf(event).get("reply"));
            assertTrue(reply.contains("ConnectException"), reply);
        }
    }

    @ParameterizedTest
    @MethodSource("usefulReplies")
    void aUsefulReplyIsNotLogged(StubReply opening, StubReply search) {
        try (StubServer server = new StubServer(request -> request.method().equals("POST") ? opening : search)) {
            callBothOperations(server.url());
            assertEquals(2, server.requests().size());
        }
        assertEquals(List.of(), logs.all());
    }

    @Test
    void theLogContextIsRestored() {
        try (StubServer server = new StubServer(request -> StubReply.of(500, ""))) {
            callBothOperations(server.url());
            assertNull(MDC.get("correlationId"));
            MDC.put("correlationId", "previous");
            callBothOperations(server.url());
            assertEquals("previous", MDC.get("correlationId"));
        }
    }

    private static Stream<StubReply> failures() {
        return Stream.of(
                StubReply.of(200, "Private body"),
                StubReply.of(302, "Private body"),
                MaintenanceReplies.problem(403, "/problems/forbidden"),
                StubReply.of(408, "Private body"),
                StubReply.of(409, "Private body"),
                MaintenanceReplies.problem(409, "/problems/idempotency-key-reused"),
                StubReply.of(429, "Private body"),
                StubReply.of(500, "Private body"),
                StubReply.of(503, "Private body"));
    }

    private static Stream<Arguments> usefulReplies() {
        return Stream.of(
                arguments(MaintenanceReplies.created("mnt-7"), MaintenanceReplies.found("mnt-7")),
                arguments(MaintenanceReplies.replayed("mnt-7"), MaintenanceReplies.found()),
                arguments(MaintenanceReplies.activeOrderExists("mnt-7"), MaintenanceReplies.found()),
                arguments(MaintenanceReplies.unidentifiedActiveOrder(), MaintenanceReplies.found()));
    }

    private static void callBothOperations(ServiceUrl url) {
        MaintenanceAdapter adapter =
                MaintenanceAdapter.callingTo(url, Duration.ofMillis(500), Clock.systemUTC());
        adapter.open();
        adapter.findActive();
    }

    private void assertBothCallsLogged(String reply) {
        assertEquals(2, logs.all().size());
        assertLogged(logs.all().getFirst(), "open", reply);
        assertLogged(logs.all().getLast(), "findActive", reply);
    }

    /** Compara el aviso entero, así que cualquier dato de más también falla. */
    private static void assertLogged(ILoggingEvent event, String operation, String reply) {
        assertEquals(Level.WARN, event.getLevel());
        assertEquals("maintenance call failed", event.getFormattedMessage());
        assertEquals(Map.of("operation", operation, "reply", reply), CapturedLogs.fieldsOf(event));
        assertEquals(Map.of("correlationId", CORRELATION_ID.toString()), event.getMDCPropertyMap());
        assertNull(event.getThrowableProxy());
    }
}
