package com.urbanmove.reservationexpiration.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationBatch;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient.CallOutcome;
import com.urbanmove.reservationexpiration.architecture.usecases.expiration.RunExpirationSweepUseCase;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.out.reservations.HttpReservationsExpirationClient;
import com.urbanmove.reservationexpiration.infrastructure.security.ServiceTokenIssuer;
import com.urbanmove.reservationexpiration.integration.FakeReservations.Received;
import com.urbanmove.reservationexpiration.integration.FakeReservations.Reply;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Pruebas de integración del adaptador HTTP contra FakeReservations: JWT, reintentos, 4xx, timeout y JSON. */
final class HttpReservationsExpirationClientTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID CORRELATION_ID = UUID.fromString("22222222-3333-4444-8555-666666666666");

    private final FakeReservations reservations = new FakeReservations();
    private final List<Duration> recordedWaits = new ArrayList<>();

    @AfterEach
    void tearDown() {
        reservations.close();
    }

    private HttpReservationsExpirationClient client(URI url, Duration timeout, Clock clock, int maxAttempts) {
        return new HttpReservationsExpirationClient(
                HttpClient.newBuilder().connectTimeout(timeout).build(),
                url,
                timeout,
                new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, clock),
                new RetryPolicy(maxAttempts, Duration.ofMillis(200), Duration.ofSeconds(2), bound -> bound),
                JSON,
                recordedWaits::add);
    }

    @Test
    void returnsBatchAndSendsFreshSignedAdminJwtAndCorrelationIdOn200() throws Exception {
        reservations.always(Reply.of(200,
                "{\"expiredCount\":2,\"reservationIds\":[\"res-0101\",\"res-0102\"],"
                        + "\"hasMore\":true,\"processedAt\":\"2026-12-07T12:15:00.000Z\"}"));
        MutableClock clock = new MutableClock(Instant.parse("2026-12-07T12:15:00Z"));
        HttpReservationsExpirationClient client = client(reservations.url(), Duration.ofSeconds(1), clock, 3);

        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

        CallOutcome.Succeeded succeeded = assertInstanceOf(CallOutcome.Succeeded.class, outcome);
        assertEquals(1, succeeded.attempts());
        ExpirationBatch batch = succeeded.batch();
        assertEquals(2, batch.expiredCount());
        assertEquals(List.of("res-0101", "res-0102"), batch.reservationIds());
        assertTrue(batch.hasMore());
        assertEquals(Instant.parse("2026-12-07T12:15:00.000Z"), batch.processedAt());
        assertTrue(recordedWaits.isEmpty());

        Received received = reservations.received().get(0);
        assertEquals("POST", received.method());
        assertEquals("/reservations/expirations", received.path());
        assertEquals("application/json", received.header("Content-Type"));
        assertEquals(CORRELATION_ID.toString(), received.header("X-Correlation-Id"));
        JsonNode requestBody = JSON.readTree(received.body());
        assertEquals(50, requestBody.get("maxBatchSize").asInt());

        String authHeader = received.header("Authorization");
        assertNotNull(authHeader);
        assertTrue(authHeader.startsWith("Bearer "));
        SignedJWT jwt = SignedJWT.parse(authHeader.substring("Bearer ".length()));
        assertEquals(JWSAlgorithm.HS256, jwt.getHeader().getAlgorithm());
        assertTrue(jwt.verify(new MACVerifier(SECRET.getBytes(StandardCharsets.UTF_8))));
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertEquals("svc-reservation-expiration", claims.getSubject());
        assertEquals(List.of("admin"), claims.getStringListClaim("roles"));
        assertEquals(Duration.ofSeconds(60), Duration.between(
                claims.getIssueTime().toInstant(),
                claims.getExpirationTime().toInstant()));

        clock.advance(Duration.ofSeconds(5));
        CallOutcome second = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);
        assertInstanceOf(CallOutcome.Succeeded.class, second);
        String secondAuthHeader = reservations.received().get(1).header("Authorization");
        assertNotEquals(authHeader, secondAuthHeader, "cada llamada debe firmar un token fresco");
    }

    @Test
    void preservesBasePathWithoutDoubleSlash() {
        try (FakeReservations prefixed = new FakeReservations("/api/v1/reservations/expirations")) {
            prefixed.always(Reply.of(200, FakeReservations.EMPTY_BATCH));
            URI baseWithTrailingSlash = URI.create(prefixed.url() + "/api/v1/");
            HttpReservationsExpirationClient client = client(
                    baseWithTrailingSlash, Duration.ofSeconds(1), Clock.systemUTC(), 1);

            CallOutcome outcome = client.expireBatch(CORRELATION_ID, new BatchSize(25));

            assertInstanceOf(CallOutcome.Succeeded.class, outcome);
            assertEquals("/api/v1/reservations/expirations", prefixed.received().get(0).path());
        }
    }

    @Test
    void retriesOn500503And429UntilSuccessAndPreservesCorrelationId() {
        reservations.then(
                Reply.of(500, "{\"type\":\"/problems/internal\"}"),
                Reply.of(429, ""),
                Reply.of(200, FakeReservations.EMPTY_BATCH));
        HttpReservationsExpirationClient client = client(
                reservations.url(), Duration.ofSeconds(1), Clock.systemUTC(), 3);

        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

        CallOutcome.Succeeded succeeded = assertInstanceOf(CallOutcome.Succeeded.class, outcome);
        assertEquals(3, succeeded.attempts());
        assertEquals(3, reservations.received().size());
        assertEquals(List.of(Duration.ofMillis(200), Duration.ofMillis(400)), recordedWaits);
        assertTrue(reservations.received().stream()
                .allMatch(r -> CORRELATION_ID.toString().equals(r.header("X-Correlation-Id"))));
    }

    @Test
    void failsAfterExhaustingRetriesOn503() {
        reservations.always(Reply.of(503, "{\"type\":\"/problems/dependency-unavailable\"}"));
        HttpReservationsExpirationClient client = client(
                reservations.url(), Duration.ofSeconds(1), Clock.systemUTC(), 3);

        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

        CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
        assertEquals(3, failed.attempts());
        assertNull(failed.cause());
        assertTrue(failed.reason().contains("503"));
        assertEquals(3, reservations.received().size());
        assertEquals(2, recordedWaits.size());
    }

    @Test
    void retriesOnNetworkErrorWhenServerIsClosed() {
        URI closedUrl = reservations.url();
        reservations.close();
        HttpReservationsExpirationClient client = client(closedUrl, Duration.ofMillis(500), Clock.systemUTC(), 3);

        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

        CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
        assertEquals(3, failed.attempts());
        assertInstanceOf(IOException.class, failed.cause());
        assertEquals(2, recordedWaits.size());
    }

    @Test
    void enforcesRealHttpTimeoutAndRetries() {
        reservations.always(new Reply(200, FakeReservations.EMPTY_BATCH, 1_200));
        HttpReservationsExpirationClient client = client(
                reservations.url(), Duration.ofMillis(250), Clock.systemUTC(), 2);

        long startNanos = System.nanoTime();
        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;

        CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
        assertEquals(2, failed.attempts());
        assertInstanceOf(HttpTimeoutException.class, failed.cause());
        assertEquals(1, recordedWaits.size());
        assertTrue(elapsedMillis < 2_000, "2 intentos de 250 ms no deben acercarse a 2,4 s: " + elapsedMillis);
    }

    @Test
    void doesNotRetryOn401403Or400() {
        for (int status : List.of(401, 403, 400)) {
            recordedWaits.clear();
            try (FakeReservations local = new FakeReservations()) {
                local.always(Reply.of(status, "{\"type\":\"/problems/error\"}"));
                HttpReservationsExpirationClient client = client(
                        local.url(), Duration.ofSeconds(1), Clock.systemUTC(), 3);

                CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

                CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
                assertEquals(1, failed.attempts(), "status " + status + " must not retry");
                assertTrue(failed.reason().contains(String.valueOf(status)));
                assertFalse(failed.reason().contains(SECRET));
                assertEquals(1, local.received().size());
                assertTrue(recordedWaits.isEmpty());
            }
        }
    }

    @Test
    void failsWithoutRetryWhen200PayloadIsCorrupted() {
        List<String> invalidBodies = List.of(
                "",
                "{not-json",
                "{\"expiredCount\":0,\"reservationIds\":[],\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":-1,\"reservationIds\":[],\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":1,\"reservationIds\":[123],\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":2,\"reservationIds\":[\"res-1\"],\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":2,\"reservationIds\":[\"res-1\",\"res-1\"],\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":1,\"reservationIds\":[\"bad-id\"],\"hasMore\":false,\"processedAt\":\"2026-12-07T12:00:00Z\"}",
                "{\"expiredCount\":0,\"reservationIds\":[],\"hasMore\":false,\"processedAt\":\"not-an-instant\"}");
        for (String invalidBody : invalidBodies) {
            recordedWaits.clear();
            try (FakeReservations local = new FakeReservations()) {
                local.always(Reply.of(200, invalidBody));
                HttpReservationsExpirationClient client = client(
                        local.url(), Duration.ofSeconds(1), Clock.systemUTC(), 3);

                CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

                CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
                assertEquals(1, failed.attempts(), "corrupted 200 payload must not retry: " + invalidBody);
                assertEquals(1, local.received().size());
                assertTrue(recordedWaits.isEmpty());
            }
        }
    }

    @Test
    void abortsRetryAndPreservesInterruptFlagWhenInterruptedDuringBackoff() {
        reservations.always(Reply.of(503, ""));
        HttpReservationsExpirationClient client = new HttpReservationsExpirationClient(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                reservations.url(),
                Duration.ofSeconds(1),
                new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, Clock.systemUTC()),
                new RetryPolicy(3, Duration.ofMillis(200), Duration.ofSeconds(2), bound -> bound),
                JSON,
                wait -> Thread.currentThread().interrupt());

        try {
            CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

            CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
            assertEquals(1, failed.attempts());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, reservations.received().size());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void retriesOnHttp408AsTransientB7() {
        reservations.then(
                Reply.of(408, "{\"type\":\"/problems/timeout\"}"),
                Reply.of(200, FakeReservations.EMPTY_BATCH));
        HttpReservationsExpirationClient client = client(
                reservations.url(), Duration.ofSeconds(1), Clock.systemUTC(), 2);

        CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);

        CallOutcome.Succeeded succeeded = assertInstanceOf(CallOutcome.Succeeded.class, outcome);
        assertEquals(2, succeeded.attempts());
        assertEquals(1, recordedWaits.size());
    }

    @Test
    void timeoutCoversSlowResponseBodyStreamingAndRetriesAsTransientM2() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        var executor = java.util.concurrent.Executors.newCachedThreadPool();
        HttpServer slowBodyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slowBodyServer.setExecutor(executor);
        slowBodyServer.createContext("/reservations/expirations", exchange -> {
            attempts.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            // Envía cabeceras 200 inmediatamente con streaming chunked (0) y se bloquea antes de enviar el cuerpo
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("{\"expiredCount\":".getBytes(StandardCharsets.UTF_8));
                out.flush();
                Thread.sleep(1_200);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // El cliente canceló la conexión al vencer el timeout.
            }
        });
        slowBodyServer.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + slowBodyServer.getAddress().getPort());
            HttpReservationsExpirationClient client = client(url, Duration.ofMillis(250), Clock.systemUTC(), 2);

            long startNanos = System.nanoTime();
            CallOutcome outcome = client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT);
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

            CallOutcome.Failed failed = assertInstanceOf(CallOutcome.Failed.class, outcome);
            assertEquals(2, failed.attempts());
            assertInstanceOf(HttpTimeoutException.class, failed.cause());
            assertEquals(2, attempts.get());
            assertTrue(elapsedMs < 1_800, "Slow body timeout must fire per attempt, elapsed=" + elapsedMs + " ms");
        } finally {
            slowBodyServer.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void closesConnectionWhenBodyExceedsTimeout() throws Exception {
        CountDownLatch clientDisconnected = new CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newCachedThreadPool();
        HttpServer endlessBodyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endlessBodyServer.setExecutor(executor);
        endlessBodyServer.createContext("/reservations/expirations", exchange -> {
            exchange.getRequestBody().readAllBytes();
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
        endlessBodyServer.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + endlessBodyServer.getAddress().getPort());
            HttpReservationsExpirationClient client = client(url, Duration.ofMillis(250), Clock.systemUTC(), 1);

            CallOutcome.Failed failed = assertInstanceOf(
                    CallOutcome.Failed.class, client.expireBatch(CORRELATION_ID, BatchSize.DEFAULT));

            assertInstanceOf(HttpTimeoutException.class, failed.cause());
            assertTrue(
                    clientDisconnected.await(3, TimeUnit.SECONDS),
                    "A timed out attempt must close its connection instead of leaking it");
        } finally {
            endlessBodyServer.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void tokenIssuerOrSendRuntimeExceptionsReturnFailedWithoutLosingPreviousBatchTotalsB4() {
        reservations.then(Reply.of(200,
                "{\"expiredCount\":2,\"reservationIds\":[\"res-0001\",\"res-0002\"],"
                        + "\"hasMore\":true,\"processedAt\":\"2026-12-07T12:00:00.000Z\"}"));

        AtomicBoolean failOnNextToken = new AtomicBoolean(false);
        Clock flakyClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                if (failOnNextToken.getAndSet(true)) {
                    throw new IllegalStateException("simulated token signing failure");
                }
                return Instant.parse("2026-12-07T12:00:00Z");
            }
        };

        HttpReservationsExpirationClient client = client(reservations.url(), Duration.ofSeconds(1), flakyClock, 3);
        RunExpirationSweepUseCase useCase = new RunExpirationSweepUseCase(client, Duration.ofSeconds(10));

        RunExpirationSweep.Result result = useCase.execute(
                new RunExpirationSweep.Command(CORRELATION_ID, BatchSize.DEFAULT, () -> 30_000L));

        RunExpirationSweep.Result.Failed failed = assertInstanceOf(RunExpirationSweep.Result.Failed.class, result);
        assertEquals(2, failed.totalExpired(), "Previous batch totals must be preserved");
        assertEquals(1, failed.batchesProcessed());
        assertEquals(2, failed.totalAttempts());
        assertInstanceOf(IllegalStateException.class, failed.cause());
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
