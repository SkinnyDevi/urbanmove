package com.urbanmove.profiles.infrastructure.out.zones;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.out.zones.ZoneCatalog.ZoneCheckResult;
import com.urbanmove.profiles.infrastructure.http.RequestContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/** Tests unitarios de HttpZoneCatalog: códigos HTTP, reintentos, propagación de cabeceras y timeout. */
final class HttpZoneCatalogTest {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Test
    void returnsExistsOn200AndForwardsAuthorizationAndCorrelationId() throws IOException {
        List<String> authHeaders = new CopyOnWriteArrayList<>();
        List<String> correlationHeaders = new CopyOnWriteArrayList<>();
        List<String> paths = new CopyOnWriteArrayList<>();
        try (TestZonesServer server = new TestZonesServer((attempt, path, auth, corr) -> {
            paths.add(path);
            authHeaders.add(auth);
            correlationHeaders.add(corr);
            return 200;
        })) {
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP,
                    server.uri(),
                    Duration.ofSeconds(3),
                    Duration.ofMillis(10),
                    () -> new RequestContext("Bearer jwt-token", "11111111-1111-4111-8111-111111111111"));

            ZoneCheckResult result = catalog.checkExists(new ZoneId("tafira"));

            assertEquals(ZoneCheckResult.EXISTS, result);
            assertEquals(List.of("/zones/tafira"), paths);
            assertEquals(List.of("Bearer jwt-token"), authHeaders);
            assertEquals(List.of("11111111-1111-4111-8111-111111111111"), correlationHeaders);
        }
    }

    @Test
    void preservesBasePathInZonesUrl() throws IOException {
        List<String> paths = new CopyOnWriteArrayList<>();
        try (TestZonesServer server = new TestZonesServer((attempt, path, auth, corr) -> {
            paths.add(path);
            return 200;
        })) {
            URI baseWithPath = URI.create(server.uri() + "/api/zones");
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, baseWithPath, Duration.ofSeconds(3), Duration.ofMillis(10), () -> null);

            assertEquals(ZoneCheckResult.EXISTS, catalog.checkExists(new ZoneId("tafira")));
            assertEquals(List.of("/api/zones/zones/tafira"), paths);
        }
    }

    @Test
    void returnsNotFoundOn404WithoutRetrying() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        try (TestZonesServer server = new TestZonesServer(attempt -> {
            calls.incrementAndGet();
            return 404;
        })) {
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, server.uri(), Duration.ofSeconds(3), Duration.ofMillis(10), () -> null);

            assertEquals(ZoneCheckResult.NOT_FOUND, catalog.checkExists(new ZoneId("missing")));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void retriesOn503AndRecoversOnSecondAttempt() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        try (TestZonesServer server = new TestZonesServer(attempt -> {
            int count = calls.incrementAndGet();
            return count == 1 ? 503 : 200;
        })) {
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, server.uri(), Duration.ofSeconds(3), Duration.ofMillis(10), () -> null);

            assertEquals(ZoneCheckResult.EXISTS, catalog.checkExists(new ZoneId("tafira")));
            assertEquals(2, calls.get());
        }
    }

    @Test
    void retriesUpToThreeAttemptsOn429And503ThenReturnsUnavailable() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        try (TestZonesServer server = new TestZonesServer(attempt -> {
            int count = calls.incrementAndGet();
            return count == 1 ? 429 : 503;
        })) {
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, server.uri(), Duration.ofSeconds(3), Duration.ofMillis(10), () -> null);

            assertEquals(ZoneCheckResult.UNAVAILABLE, catalog.checkExists(new ZoneId("tafira")));
            assertEquals(3, calls.get());
        }
    }

    @Test
    void doesNotRetryNonRetryable400Response() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        try (TestZonesServer server = new TestZonesServer(attempt -> {
            calls.incrementAndGet();
            return 400;
        })) {
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, server.uri(), Duration.ofSeconds(3), Duration.ofMillis(10), () -> null);

            assertEquals(ZoneCheckResult.UNAVAILABLE, catalog.checkExists(new ZoneId("tafira")));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void respectsConfiguredTimeoutAndReturnsUnavailableAfterRetries() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        ExecutorService executor = Executors.newCachedThreadPool();
        HttpServer slowServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slowServer.setExecutor(executor);
        slowServer.createContext("/", exchange -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        slowServer.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + slowServer.getAddress().getPort());
            HttpZoneCatalog catalog = new HttpZoneCatalog(
                    HTTP, uri, Duration.ofMillis(80), Duration.ofMillis(5), () -> null);

            assertEquals(ZoneCheckResult.UNAVAILABLE, catalog.checkExists(new ZoneId("tafira")));
            assertEquals(3, calls.get());
        } finally {
            slowServer.stop(0);
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface Handler {
        int handle(int attempt, String path, String authorization, String correlationId);
    }

    private static final class TestZonesServer implements AutoCloseable {
        private final HttpServer server;

        TestZonesServer(IntUnaryOperator statusByAttempt) throws IOException {
            this((attempt, path, auth, corr) -> statusByAttempt.applyAsInt(attempt));
        }

        TestZonesServer(Handler handler) throws IOException {
            AtomicInteger attempts = new AtomicInteger();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                int status = handler.handle(
                        attempts.incrementAndGet(),
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
            server.start();
        }

        URI uri() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
