package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.http.BrokenServer;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Cerrar el cliente abandona lo que esté en curso y no permite nada más. */
class ClosedHttpClientTest {

    private final TimedHttpClient client = new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT);

    @Test
    void closingAbandonsTheCallInProgressAndClosesItsConnection() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        try (BrokenServer server = new BrokenServer("", BrokenServer.Ending.SILENCE, received::countDown)) {
            HttpRequest request = HttpRequest.newBuilder(server.url().base()).build();
            CompletableFuture<HttpReply> reply = CompletableFuture.supplyAsync(() -> client.send(request));
            assertTrue(received.await(10, TimeUnit.SECONDS));
            long start = System.nanoTime();
            client.close();
            assertInstanceOf(HttpReply.NoReply.class, reply.get(10, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - start < Duration.ofSeconds(1).toNanos());
            assertTrue(server.clientClosed(1));
            assertInstanceOf(HttpReply.NoReply.class, client.send(request));
            assertEquals(1, server.requests());
        }
    }
}
