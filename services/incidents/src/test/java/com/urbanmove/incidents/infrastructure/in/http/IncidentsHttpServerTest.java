package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.infrastructure.logging.CapturedLogs.fieldsOf;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.ListeningPort;
import com.urbanmove.incidents.infrastructure.in.http.ActionHandlers.ActionName;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.scheduling.ObservedThread;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs.ProductionLogs;
import java.io.IOException;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** El servidor al cerrarse, ante un fallo inesperado y en lo que registra. */
class IncidentsHttpServerTest extends ApiScenario {

    private static final String HEALTH = "GET /health HTTP/1.1\r\nHost: x\r\n";

    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    /** Mientras se cierra, termina lo que atiende y rechaza lo que llega por una conexión ya abierta. */
    @Test
    void aRequestThatArrivesWhileClosingGetsAProblemAndTheCurrentOneFinishes() throws Exception {
        int port = server.port();
        useCases.run(command -> {
            received.countDown();
            awaitRelease();
            return new ReportIncident.Outcome.AvailabilityUnavailable();
        });
        try (Socket open = new Socket("127.0.0.1", port)) {
            open.setSoTimeout(10_000);
            write(open, HEALTH + "\r\n");
            assertTrue(open.getInputStream().read() >= 0);
            CompletableFuture<HttpResponse<String>> current =
                    CompletableFuture.supplyAsync(() -> Operations.REPORT.as(USER_TOKEN).sendTo(port));
            assertTrue(received.await(10, TimeUnit.SECONDS));
            Thread closing = Thread.ofPlatform().start(server::close);
            new ObservedThread(closing).awaitTimedWait();
            assertFalse(new ListeningPort(port).accepts());
            write(open, HEALTH + "X-Correlation-Id: " + CORRELATION_ID + "\r\nConnection: close\r\n\r\n");
            assertRejected(new String(open.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            released.countDown();
            assertProblem(503, "/problems/dependency-unavailable", current.get(10, TimeUnit.SECONDS));
            closing.join();
        }
    }

    private static void assertRejected(String replies) {
        String last = replies.substring(replies.lastIndexOf("HTTP/1.1"));
        assertTrue(last.startsWith("HTTP/1.1 503"), last);
        assertTrue(last.contains("Content-Type: application/problem+json"), last);
        String body = last.substring(last.indexOf("\r\n\r\n"));
        assertEquals("/problems/service-unavailable", json(body).path("type").asText());
        assertTrue(last.contains("X-Correlation-Id: " + CORRELATION_ID), last);
        assertEquals(CORRELATION_ID.toString(), json(body).path("correlationId").asText());
    }

    private static void write(Socket socket, String request) throws IOException {
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
    }

    private void awaitRelease() {
        try {
            assertTrue(released.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException("The request in progress was interrupted", interrupted);
        }
    }

    /** Un fallo inesperado queda en los logs de producción y no se cuenta al cliente. */
    @Nested
    class UnexpectedFailures {

        @AutoClose
        private final ProductionLogs logs = ProductionLogs.start();

        @Test
        void anExceptionIsLoggedAndRevealsNothing() {
            useCases.run(input -> {
                throw new IllegalStateException("private detail");
            });
            assertHiddenFromTheClient();
            assertLogged("java.lang.IllegalStateException: private detail");
        }

        /** De los `Error` se ocupa Javalin, que los escribe con su propio logger. */
        @Test
        void anErrorIsLoggedAndRevealsNothing() {
            useCases.run(input -> {
                throw new StackOverflowError("private detail");
            });
            assertHiddenFromTheClient();
            assertLogged("java.lang.StackOverflowError: private detail");
        }

        private void assertHiddenFromTheClient() {
            JsonNode problem = assertProblem(500, "/problems/internal", send(
                    Operations.GET.as(USER_TOKEN).with("X-Correlation-Id", CORRELATION_ID.toString())));
            assertFalse(problem.toString().contains("private"), problem.toString());
            assertFalse(problem.toString().contains("java"), problem.toString());
            assertEquals("/incidents/inc-0089", problem.path("instance").asText());
        }

        private void assertLogged(String cause) {
            List<String> lines = logs.lines();
            assertEquals(1, lines.size(), lines::toString);
            JsonNode line = json(lines.getFirst());
            assertEquals("ERROR", line.path("level").asText());
            assertEquals(CORRELATION_ID.toString(), line.path("correlationId").asText());
            String exception = line.path("context").path("exception").asText();
            assertTrue(exception.startsWith(cause), exception);
        }
    }

    /** Hechos de negocio que se registran, sin datos privados. */
    @Nested
    class RequestLogs {

        private static final Incident INCIDENT = inProgress(new Queued(T0));

        @AutoClose
        private final CapturedLogs logs = CapturedLogs.of(IncidentsHttpApi.class.getPackage());

        @Test
        void aNewIncidentIsLoggedOnce() throws Exception {
            useCases.answerWith(new ReportIncident.Outcome.Reported(INCIDENT));
            sendIdentified(Operations.REPORT.as(USER_TOKEN));
            assertInfo("Incident reported", Map.of("incidentId", "inc-0089"));
            useCases.answerWith(new ReportIncident.Outcome.Replayed(INCIDENT));
            sendIdentified(Operations.REPORT.as(USER_TOKEN));
            assertEquals(1, logs.all().size());
        }

        @Test
        void eachAppliedActionIsLoggedWithItsName() throws Exception {
            useCases.answerWith(new PerformIncidentAction.Outcome.Applied(INCIDENT));
            List<Call> actions =
                    List.of(Operations.START, Operations.RESOLVE, Operations.REJECT, Operations.RETRY_RELAY);
            for (Call action : actions) {
                sendIdentified(action.as(ADMIN_TOKEN));
            }
            for (ActionName name : ActionName.values()) {
                assertInfo("Incident action applied", Map.of("incidentId", "inc-0089", "action", name));
            }
            useCases.answerWith(new PerformIncidentAction.Outcome.Replayed(INCIDENT));
            sendIdentified(Operations.START.as(ADMIN_TOKEN));
            assertEquals(actions.size(), logs.all().size());
        }

        private void sendIdentified(Call call) {
            assertTrue(send(call.with("X-Correlation-Id", CORRELATION_ID.toString())).statusCode() < 300);
        }

        private void assertInfo(String message, Map<String, Object> fields) throws InterruptedException {
            ILoggingEvent event = logs.next();
            assertEquals(Level.INFO, event.getLevel());
            assertEquals(message, event.getFormattedMessage());
            assertEquals(fields, fieldsOf(event));
            assertEquals(CORRELATION_ID.toString(), event.getMDCPropertyMap().get("correlationId"));
        }
    }
}
