package com.urbanmove.identity.infrastructure.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class HealthCheckHandlerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Test
    void returns200UpWhenCriticalIsUpEvenIfNonCriticalIsDown() throws Exception {
        HealthCheckHandler handler = new HealthCheckHandler("identity-service", List.of(
                stubCheck("dynamodb", true, new ProbeResult.Up()),
                stubCheck("sns", false, new ProbeResult.Down("SNS timeout after 2s"))));

        HttpResponse<String> response = callHealth(handler);

        assertEquals(200, response.statusCode());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("UP", body.get("status").asText());
        assertEquals("identity-service", body.get("service").asText());
        assertEquals("UP", body.get("checks").get("dynamodb").asText());
        assertEquals("DOWN", body.get("checks").get("sns").asText());
        assertFalse(response.body().contains("timeout"), "Down reason must not be exposed in HTTP body");
        assertOnlyAllowedTopLevelFields(body);
    }

    @Test
    void returns503DownWhenCriticalCheckIsDown() throws Exception {
        HealthCheckHandler handler = new HealthCheckHandler("identity-service", List.of(
                stubCheck("dynamodb", true, new ProbeResult.Down("Table missing")),
                stubCheck("sns", false, new ProbeResult.Up())));

        HttpResponse<String> response = callHealth(handler);

        assertEquals(503, response.statusCode());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("DOWN", body.get("status").asText());
        assertEquals("identity-service", body.get("service").asText());
        assertEquals("DOWN", body.get("checks").get("dynamodb").asText());
        assertEquals("UP", body.get("checks").get("sns").asText());
        assertFalse(response.body().contains("Table missing"), "Down reason must not be exposed in HTTP body");
        assertOnlyAllowedTopLevelFields(body);
    }

    @Test
    void hangingNonCriticalProbeTimesOutWithinBoundedTotalBudgetAndStillReturns200Up() throws Exception {
        HealthCheck hangingSns = new HealthCheck() {
            @Override
            public String name() {
                return "sns";
            }

            @Override
            public boolean critical() {
                return false;
            }

            @Override
            public ProbeResult check() {
                try {
                    Thread.sleep(2_000L);
                    return new ProbeResult.Up();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new ProbeResult.Down("Interrupted");
                }
            }
        };

        HealthCheckHandler handler = new HealthCheckHandler(
                "identity-service",
                List.of(stubCheck("dynamodb", true, new ProbeResult.Up()), hangingSns),
                Duration.ofMillis(200));

        Javalin app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.routes.get("/health", handler);
        });
        app.start(0);
        try {
            long startNanos = System.nanoTime();
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://localhost:" + app.port() + "/health")).GET().build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

            assertEquals(200, response.statusCode());
            assertTrue(elapsedMs < 500L, "Expected bounded response < 500 ms, took " + elapsedMs + " ms");
            JsonNode body = JSON.readTree(response.body());
            assertEquals("UP", body.get("status").asText());
            assertEquals("UP", body.get("checks").get("dynamodb").asText());
            assertEquals("DOWN", body.get("checks").get("sns").asText());
            assertFalse(response.body().contains("Timed out"), "Timeout reason must not leak into JSON");
            assertOnlyAllowedTopLevelFields(body);
        } finally {
            app.stop();
        }
    }

    private static void assertOnlyAllowedTopLevelFields(JsonNode body) {
        Set<String> allowed = Set.of("status", "service", "checks");
        body.fieldNames().forEachRemaining(field ->
                assertEquals(true, allowed.contains(field), "Unexpected health field: " + field));
    }

    private static HttpResponse<String> callHealth(HealthCheckHandler handler) throws Exception {
        Javalin app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.routes.get("/health", handler);
        });
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://localhost:" + app.port() + "/health")).GET().build();
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } finally {
            app.stop();
        }
    }

    private static HealthCheck stubCheck(String name, boolean critical, ProbeResult result) {
        return new HealthCheck() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public boolean critical() {
                return critical;
            }

            @Override
            public ProbeResult check() {
                return result;
            }
        };
    }
}
