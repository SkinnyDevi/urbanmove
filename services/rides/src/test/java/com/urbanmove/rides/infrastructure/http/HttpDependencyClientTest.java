package com.urbanmove.rides.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Pruebas de los plazos de `HttpDependencyClient`: por intento (incluido el cuerpo) y total de la llamada. */
class HttpDependencyClientTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private ExecutorService serverThreads;
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        serverThreads = Executors.newCachedThreadPool();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverThreads);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        serverThreads.shutdownNow();
    }

    @Test
    void stopsRetryingOnceTotalDeadlineIsExhausted() {
        AtomicInteger calls = new AtomicInteger();
        serve(exchange -> {
            calls.incrementAndGet();
            sleep(220);
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        HttpDependencyClient client = client(Duration.ofSeconds(2), Duration.ofMillis(300));

        long elapsedMs = elapsedMsOf(
                () -> assertInstanceOf(HttpDependencyClient.Result.Unavailable.class, client.get("/slow")));

        assertTrue(calls.get() <= 2, "The total deadline must prevent the 3rd attempt, got " + calls.get());
        assertTrue(elapsedMs < 600, "Expected a call bounded by the total deadline, got " + elapsedMs + " ms");
    }

    @Test
    void attemptTimeoutCoversBodyAndClosesConnection() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch firstTwoDisconnected = new CountDownLatch(2);
        serve(exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(200, 0);
            OutputStream body = exchange.getResponseBody();
            try {
                while (sleep(10)) {
                    body.write(' ');
                    body.flush();
                }
            } catch (IOException clientClosedConnection) {
                firstTwoDisconnected.countDown();
            }
        });
        HttpDependencyClient client = client(Duration.ofMillis(120), Duration.ofMillis(400));

        long elapsedMs = elapsedMsOf(
                () -> assertInstanceOf(HttpDependencyClient.Result.Unavailable.class, client.get("/endless-body")));

        assertTrue(calls.get() >= 2, "A body timeout is transient and must be retried, got " + calls.get());
        assertTrue(elapsedMs < 1_000, "Expected a call bounded by the total deadline, got " + elapsedMs + " ms");
        assertTrue(
                firstTwoDisconnected.await(3, TimeUnit.SECONDS),
                "A timed out attempt must close its connection instead of leaking it");
    }

    @Test
    void recoversFromTransientErrorWithinDeadline() {
        AtomicInteger calls = new AtomicInteger();
        serve(exchange -> {
            exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 429 : 404, -1);
            exchange.close();
        });

        var received = assertInstanceOf(
                HttpDependencyClient.Result.Received.class,
                client(Duration.ofSeconds(2), Duration.ofSeconds(4)).get("/flaky"));

        assertEquals(404, received.status());
        assertEquals(2, calls.get());
    }

    @Test
    void rejectsNonPositiveTimeoutsAndBoundsDefaultDeadline() {
        assertThrows(IllegalArgumentException.class, () -> client(Duration.ZERO, Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> client(Duration.ofSeconds(1), Duration.ZERO));
        assertTrue(HttpDependencyClient.DEFAULT_TOTAL_DEADLINE.compareTo(Duration.ofSeconds(5)) <= 0);
    }

    private void serve(HttpHandler handler) {
        server.createContext("/", handler);
    }

    private HttpDependencyClient client(Duration attemptTimeout, Duration totalDeadline) {
        return new HttpDependencyClient(
                "zones",
                HTTP,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                attemptTimeout,
                Duration.ofMillis(5),
                totalDeadline,
                Clock.systemUTC(),
                () -> null);
    }

    private static long elapsedMsOf(Runnable action) {
        long startedNanos = System.nanoTime();
        action.run();
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
