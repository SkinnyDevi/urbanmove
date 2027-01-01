package com.urbanmove.reservations.infrastructure.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.urbanmove.reservations.infrastructure.health.probe.AvailabilityHealthCheck;
import io.javalin.Javalin;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** Tests unitarios de HealthCheckHandler y AvailabilityHealthCheck: sondas paralelas, timeout total y ruta base. */
final class HealthCheckHandlerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Test
    void returns200UpWhenCriticalDynamoIsUpEvenIfNonCriticalDependenciesAreDown() throws Exception {
        HealthCheckHandler handler = new HealthCheckHandler(
                "reservations-service",
                List.of(
                        fixed("dynamodb", true, new ProbeResult.Up()),
                        fixed("sns", false, new ProbeResult.Down("timeout contacting sns")),
                        fixed("sqs", false, new ProbeResult.Down("timeout contacting sqs")),
                        fixed("availability", false, new ProbeResult.Down("HTTP 503"))));

        HttpResponse<String> response = callHealth(handler);

        assertEquals(200, response.statusCode());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("UP", body.get("status").asText());
        assertEquals("reservations-service", body.get("service").asText());
        assertEquals("UP", body.get("checks").get("dynamodb").asText());
        assertEquals("DOWN", body.get("checks").get("sns").asText());
        assertEquals("DOWN", body.get("checks").get("sqs").asText());
        assertEquals("DOWN", body.get("checks").get("availability").asText());
        assertFalse(response.body().contains("timeout contacting sns"));
        assertFalse(response.body().contains("timeout contacting sqs"));
        assertFalse(response.body().contains("HTTP 503"));
    }

    @Test
    void returns503DownWhenCriticalDynamoIsDown() throws Exception {
        HealthCheckHandler handler = new HealthCheckHandler(
                "reservations-service",
                List.of(
                        fixed("dynamodb", true, new ProbeResult.Down("connection refused")),
                        fixed("sns", false, new ProbeResult.Up()),
                        fixed("sqs", false, new ProbeResult.Up()),
                        fixed("availability", false, new ProbeResult.Up())));

        HttpResponse<String> response = callHealth(handler);

        assertEquals(503, response.statusCode());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("DOWN", body.get("status").asText());
        assertEquals("reservations-service", body.get("service").asText());
        assertEquals("DOWN", body.get("checks").get("dynamodb").asText());
        assertEquals("UP", body.get("checks").get("sns").asText());
        assertEquals("UP", body.get("checks").get("sqs").asText());
        assertEquals("UP", body.get("checks").get("availability").asText());
        assertFalse(response.body().contains("connection refused"));
    }

    @Test
    void returns200UpWithinBoundedTotalTimeoutWhenNonCriticalProbesHang() throws Exception {
        HealthCheckHandler handler = new HealthCheckHandler(
                "reservations-service",
                List.of(
                        fixed("dynamodb", true, new ProbeResult.Up()),
                        hanging("sns", false, Duration.ofSeconds(2)),
                        hanging("sqs", false, Duration.ofSeconds(2)),
                        hanging("availability", false, Duration.ofSeconds(2))),
                Duration.ofMillis(200));

        long startNanos = System.nanoTime();
        HttpResponse<String> response = callHealth(handler);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        assertEquals(200, response.statusCode());
        assertTrue(elapsedMs < 500, "Expected /health to finish in < 500 ms but took " + elapsedMs + " ms");
        JsonNode body = JSON.readTree(response.body());
        assertEquals("UP", body.get("status").asText());
        assertEquals("UP", body.get("checks").get("dynamodb").asText());
        assertEquals("DOWN", body.get("checks").get("sns").asText());
        assertEquals("DOWN", body.get("checks").get("sqs").asText());
        assertEquals("DOWN", body.get("checks").get("availability").asText());
    }

    @Test
    void availabilityHealthCheckPreservesBasePath() throws Exception {
        List<String> paths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            URI baseWithPath = URI.create(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/api/availability/");
            AvailabilityHealthCheck check = new AvailabilityHealthCheck(HTTP, baseWithPath);

            assertInstanceOf(ProbeResult.Up.class, check.check());
            assertEquals(List.of("/api/availability/health"), paths);
        } finally {
            server.stop(0);
        }
    }

    private static HealthCheck fixed(String name, boolean critical, ProbeResult result) {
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

    private static HealthCheck hanging(String name, boolean critical, Duration sleepDuration) {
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
                try {
                    Thread.sleep(sleepDuration);
                    return new ProbeResult.Up();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new ProbeResult.Down("Interrupted");
                }
            }
        };
    }

    private static HttpResponse<String> callHealth(HealthCheckHandler handler)
            throws IOException, InterruptedException {
        Javalin app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.routes.get("/health", handler);
        });
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } finally {
            app.stop();
        }
    }
}
