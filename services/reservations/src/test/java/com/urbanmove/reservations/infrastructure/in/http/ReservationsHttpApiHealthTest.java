package com.urbanmove.reservations.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.infrastructure.health.HealthCheck;
import com.urbanmove.reservations.infrastructure.health.HealthCheckHandler;
import com.urbanmove.reservations.infrastructure.health.ProbeResult;
import com.urbanmove.reservations.infrastructure.http.context.RequestContext;
import com.urbanmove.reservations.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Tests HTTP unitarios (sin Docker) de ReservationsHttpApi: /health, X-Correlation-Id y errores 404/405 RFC 7807. */
final class ReservationsHttpApiHealthTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    @Test
    void returns200UpOnHealthAndPropagatesCanonicalCorrelationId() throws Exception {
        String correlationId = "11111111-1111-4111-8111-111111111111";
        RequestContextHolder holder = new RequestContextHolder();
        AtomicReference<RequestContext> observedAfter = new AtomicReference<>(
                new RequestContext("sentinel", "sentinel"));
        AtomicReference<String> observedMdcAfter = new AtomicReference<>("sentinel");
        CountDownLatch afterRan = new CountDownLatch(1);

        Javalin app = buildApp(holder, () -> new ProbeResult.Up());
        app.unsafe.routes.after(ctx -> {
            observedAfter.set(holder.get());
            observedMdcAfter.set(MDC.get(JsonLogEncoder.CORRELATION_ID));
            afterRan.countDown();
        });
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", correlationId)
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals(correlationId, response.headers().firstValue("X-Correlation-Id").orElse(""));
            JsonNode body = JSON.readTree(response.body());
            assertEquals("UP", body.get("status").asText());
            assertEquals("reservations-service", body.get("service").asText());
            assertEquals("UP", body.get("checks").get("dynamodb").asText());
            assertTrue(afterRan.await(2, TimeUnit.SECONDS), "after hook did not run");
            assertNull(observedAfter.get(), "RequestContextHolder must be cleared after response");
            assertNull(observedMdcAfter.get(), "MDC correlationId must be cleared after response");
        } finally {
            app.stop();
        }
    }

    @Test
    void returns503DownWhenCriticalDynamoDbProbeFails() throws Exception {
        String correlationId = "22222222-2222-4222-8222-222222222222";
        Javalin app = buildApp(new RequestContextHolder(), () -> new ProbeResult.Down("connection refused"));
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", correlationId)
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(503, response.statusCode());
            assertEquals(correlationId, response.headers().firstValue("X-Correlation-Id").orElse(""));
            JsonNode body = JSON.readTree(response.body());
            assertEquals("DOWN", body.get("status").asText());
            assertEquals("reservations-service", body.get("service").asText());
            assertEquals("DOWN", body.get("checks").get("dynamodb").asText());
        } finally {
            app.stop();
        }
    }

    @Test
    void replacesNonCanonicalCorrelationIdHeaderWithCanonicalUuid() throws Exception {
        Javalin app = buildApp(new RequestContextHolder(), () -> new ProbeResult.Up());
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", "1-2-3-4-5")
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            String returned = response.headers().firstValue("X-Correlation-Id").orElse("");
            assertNotEquals("1-2-3-4-5", returned);
            assertTrue(CANONICAL_UUID.matcher(returned).matches(), "Expected canonical UUID but got: " + returned);
        } finally {
            app.stop();
        }
    }

    @Test
    void returnsRfc7807ProblemDetailsFor405And404() throws Exception {
        String correlationId = "33333333-3333-4333-8333-333333333333";
        Javalin app = buildApp(new RequestContextHolder(), () -> new ProbeResult.Up());
        app.start(0);
        try {
            HttpRequest methodNotAllowed = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", correlationId)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();

            HttpResponse<String> resp405 = HTTP.send(methodNotAllowed, HttpResponse.BodyHandlers.ofString());
            assertEquals(405, resp405.statusCode());
            assertTrue(resp405.headers().firstValue("Content-Type").orElse("")
                    .startsWith(ReservationsHttpApi.PROBLEM_JSON));
            assertEquals(correlationId, resp405.headers().firstValue("X-Correlation-Id").orElse(""));
            JsonNode body405 = JSON.readTree(resp405.body());
            assertEquals("/problems/method-not-allowed", body405.get("type").asText());
            assertEquals(405, body405.get("status").asInt());
            assertEquals("/health", body405.get("instance").asText());
            assertEquals(correlationId, body405.get("correlationId").asText());

            HttpRequest notFound = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/does-not-exist"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", correlationId)
                    .GET()
                    .build();

            HttpResponse<String> resp404 = HTTP.send(notFound, HttpResponse.BodyHandlers.ofString());
            assertEquals(404, resp404.statusCode());
            assertTrue(resp404.headers().firstValue("Content-Type").orElse("")
                    .startsWith(ReservationsHttpApi.PROBLEM_JSON));
            assertEquals(correlationId, resp404.headers().firstValue("X-Correlation-Id").orElse(""));
            JsonNode body404 = JSON.readTree(resp404.body());
            assertEquals("/problems/not-found", body404.get("type").asText());
            assertEquals(404, body404.get("status").asInt());
            assertEquals("/does-not-exist", body404.get("instance").asText());
            assertEquals(correlationId, body404.get("correlationId").asText());
        } finally {
            app.stop();
        }
    }

    private static Javalin buildApp(RequestContextHolder holder, java.util.function.Supplier<ProbeResult> dynamoProbe) {
        HealthCheckHandler healthHandler = new HealthCheckHandler(
                "reservations-service",
                List.of(new HealthCheck() {
                    @Override
                    public String name() {
                        return "dynamodb";
                    }

                    @Override
                    public boolean critical() {
                        return true;
                    }

                    @Override
                    public ProbeResult check() {
                        return dynamoProbe.get();
                    }
                }));
        return ReservationsHttpApi.create(
                JSON,
                new TokenVerifier(SECRET),
                healthHandler,
                holder);
    }
}
