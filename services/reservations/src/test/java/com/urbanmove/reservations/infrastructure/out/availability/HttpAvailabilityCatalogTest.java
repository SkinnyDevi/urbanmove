package com.urbanmove.reservations.infrastructure.out.availability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.reservations.infrastructure.http.context.RequestContext;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Tests unitarios de `HttpAvailabilityCatalog` contra un servidor HTTP local (cabeceras, reintentos y estados). */
final class HttpAvailabilityCatalogTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    private static final VehicleId VEH_ID = new VehicleId("veh-0042");

    @Test
    void parsesAvailableVehicleAndForwardsAuthorizationAndCorrelationId() throws Exception {
        AtomicReference<String> observedAuth = new AtomicReference<>();
        AtomicReference<String> observedCorr = new AtomicReference<>();
        AtomicReference<String> observedPath = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            observedPath.set(exchange.getRequestURI().getPath());
            observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            observedCorr.set(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
            byte[] body = """
                    {"vehicleId":"veh-0042","vehicleType":"SCOOTER","zoneId":"tafira","status":"AVAILABLE","reservable":true,"updatedAt":"2026-11-15T09:00:00.000Z"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofSeconds(3),
                            Duration.ZERO,
                            () -> new RequestContext("Bearer test-jwt", "11111111-1111-4111-8111-111111111111")),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"));

            var available = assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Available.class,
                    catalog.checkVehicle(VEH_ID));
            assertEquals(VehicleType.SCOOTER, available.vehicleType());
            assertEquals(new ZoneId("tafira"), available.zoneId());
            assertEquals("/availability/vehicles/veh-0042", observedPath.get());
            assertEquals("Bearer test-jwt", observedAuth.get());
            assertEquals("11111111-1111-4111-8111-111111111111", observedCorr.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mapsNonAvailableStatesAnd404WithoutRetrying() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                byte[] body = """
                        {"vehicleId":"veh-0042","vehicleType":"BIKE","zoneId":"tafira","status":"RESERVED","reservable":false,"updatedAt":"2026-11-15T09:00:00.000Z"}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } else {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofSeconds(3),
                            Duration.ZERO,
                            () -> null),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()));

            var reserved = assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.NotAvailable.class,
                    catalog.checkVehicle(VEH_ID));
            assertEquals(VehicleState.RESERVED, reserved.currentState());
            assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.NotFound.class,
                    catalog.checkVehicle(VEH_ID));
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesOn5xxAnd429UpToThreeTimesAndReturnsUnavailableWhenExhausted() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int attempt = calls.incrementAndGet();
            if (attempt <= 2) {
                exchange.sendResponseHeaders(attempt == 1 ? 503 : 429, -1);
                exchange.close();
            } else if (attempt == 3) {
                byte[] body = """
                        {"vehicleId":"veh-0042","vehicleType":"BIKE","zoneId":"triana","status":"AVAILABLE","reservable":true,"updatedAt":"2026-11-15T09:00:00.000Z"}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } else {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            }
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofSeconds(3),
                            Duration.ofMillis(1),
                            () -> null),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()));

            // Primera llamada: 503 -> 429 -> 200 (éxito al 3er intento)
            var recovered = assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Available.class,
                    catalog.checkVehicle(VEH_ID));
            assertEquals(VehicleType.BIKE, recovered.vehicleType());
            assertEquals(3, calls.get());

            // Segunda llamada: 500 x 3 -> Unavailable
            assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Unavailable.class,
                    catalog.checkVehicle(VEH_ID));
            assertEquals(6, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsRetryingWhenTotalDeadlineIsExhaustedB7() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(220);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofSeconds(2),
                            Duration.ofMillis(20),
                            () -> null),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    Duration.ofMillis(250),
                    java.time.Clock.systemUTC());

            long startedNanos = System.nanoTime();
            assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Unavailable.class,
                    catalog.checkVehicle(VEH_ID));
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

            // Con 220 ms por respuesta y deadline total de 250 ms, el plazo total corta antes de completar los 3 intentos (660+ ms)
            org.junit.jupiter.api.Assertions.assertTrue(
                    calls.get() <= 2, "Expected retries to stop before 3rd attempt, got " + calls.get());
            org.junit.jupiter.api.Assertions.assertTrue(
                    elapsedMs < 500, "Expected bounded total duration, got " + elapsedMs + " ms");
            org.junit.jupiter.api.Assertions.assertTrue(
                    HttpAvailabilityCatalog.DEFAULT_TOTAL_DEADLINE.compareTo(Duration.ofSeconds(5)) <= 0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void closesConnectionWhenBodyExceedsAttemptTimeout() throws Exception {
        CountDownLatch clientDisconnected = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            try {
                while (true) {
                    out.write(' ');
                    out.flush();
                    Thread.sleep(10);
                }
            } catch (IOException connectionClosed) {
                clientDisconnected.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofMillis(120),
                            Duration.ofMillis(10),
                            () -> null),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    Duration.ofMillis(350),
                    java.time.Clock.systemUTC());

            assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Unavailable.class,
                    catalog.checkVehicle(VEH_ID));

            org.junit.jupiter.api.Assertions.assertTrue(
                    clientDisconnected.await(3, TimeUnit.SECONDS),
                    "A timed out attempt must close its connection instead of leaking it");
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void timesOutAndRetriesAsTransientWhenServerSendsHeadersAndNeverFinishesBody() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch releaseHandlers = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            // Declara 200 bytes pero solo escribe el prefijo y bloquea sin cerrar el cuerpo
            exchange.sendResponseHeaders(200, 200);
            try {
                OutputStream out = exchange.getResponseBody();
                out.write("{\"vehicleId\":\"veh-0042\"".getBytes(StandardCharsets.UTF_8));
                out.flush();
                releaseHandlers.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            } catch (Exception _) {
                // La conexión puede haberse cancelado al vencer el plazo en el cliente.
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                    new HttpClientSettings(
                            HTTP,
                            Duration.ofMillis(120),
                            Duration.ofMillis(10),
                            () -> null),
                    JSON,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    Duration.ofMillis(350),
                    java.time.Clock.systemUTC());

            long startedNanos = System.nanoTime();
            assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Unavailable.class,
                    catalog.checkVehicle(VEH_ID));
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

            org.junit.jupiter.api.Assertions.assertTrue(
                    calls.get() >= 2,
                    "Body timeout must be treated as transient and retried while deadline allows, got calls=" + calls.get());
            org.junit.jupiter.api.Assertions.assertTrue(
                    elapsedMs < 1_000,
                    "Body timeout must cancel the future and finish within bounded deadline, got " + elapsedMs + " ms");
        } finally {
            releaseHandlers.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
