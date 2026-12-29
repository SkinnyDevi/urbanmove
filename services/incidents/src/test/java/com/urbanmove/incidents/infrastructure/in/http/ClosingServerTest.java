package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.ObservedThread;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.ListeningPort;
import java.io.IOException;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Mientras el servidor se cierra, termina lo que atiende y rechaza lo que llega por una conexión ya abierta. */
class ClosingServerTest extends ApiScenario {

    private static final String HEALTH = "GET /health HTTP/1.1\r\nHost: x\r\n";

    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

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
}
