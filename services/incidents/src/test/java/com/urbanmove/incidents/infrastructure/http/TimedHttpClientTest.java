package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.http.BrokenServer;
import com.urbanmove.incidents.http.BrokenServer.Ending;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Una llamada HTTP: resultado, tiempo máximo y cierre de la conexión. */
@Timeout(20)
class TimedHttpClientTest {

    private static final Duration SHORT = Duration.ofMillis(500);
    private static final String HALF_BODY = "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nhalf";

    private final TimedHttpClient patient = new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT);
    private final TimedHttpClient hasty = new TimedHttpClient(SHORT);

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 302, 401, 404, 407, 503})
    void anyCompleteReplyIsReceivedAfterOneCall(int status) {
        String body = status == 204 ? "" : "ñandú";
        Map<String, String> elsewhere = Map.of("Location", "/elsewhere");
        try (StubServer server = new StubServer(request -> new StubReply(status, elsewhere, body))) {
            assertEquals(new HttpReply.Received(status, body), patient.send(get(server.url())));
            assertEquals(1, server.requests().size());
            assertEquals(List.of(), server.requests().getFirst().header("Upgrade"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200 OK\r\nContent-", HALF_BODY})
    void aReplyThatNeverEndsIsAbandonedInTimeClosingItsConnection(String partialReply) throws Exception {
        try (BrokenServer server = new BrokenServer(partialReply, Ending.SILENCE)) {
            long start = System.nanoTime();
            assertEquals(new HttpReply.NoReply("no complete reply in 500 ms"), hasty.send(get(server.url())));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(elapsed.compareTo(SHORT) >= 0, elapsed::toString);
            assertTrue(elapsed.compareTo(SHORT.plusSeconds(2)) < 0, elapsed::toString);
            assertTrue(server.clientClosed(1));
            assertEquals(1, server.requests());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200 OK\r\nContent-", HALF_BODY})
    void aConnectionCutByTheServerIsNotRepeated(String partialReply) throws Exception {
        try (BrokenServer server = new BrokenServer(partialReply, Ending.CUT)) {
            assertInstanceOf(HttpReply.NoReply.class, patient.send(get(server.url())));
            assertInstanceOf(HttpReply.NoReply.class, patient.send(post(server.url())));
            assertEquals(2, server.requests());
        }
    }

    @Test
    void aRefusedConnectionIsNoReply() throws Exception {
        BrokenServer server = new BrokenServer("", Ending.CUT);
        server.close();
        HttpReply reply = patient.send(get(server.url()));
        assertTrue(assertInstanceOf(HttpReply.NoReply.class, reply).reason().contains("ConnectException"));
    }

    @Test
    void theAvailableTimeCanOnlyShortenTheCall() throws Exception {
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
            HttpRequest request = get(server.url());
            assertEquals(
                    new HttpReply.NoReply("no complete reply in 400 ms"),
                    patient.send(request, Duration.ofMillis(400)));
            assertEquals(new HttpReply.NoReply("no complete reply in 500 ms"), hasty.send(request, Duration.ofDays(1)));
            assertEquals(2, server.requests());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void nothingIsSentWithoutTimeLeft(long nanos) throws Exception {
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
            assertEquals(
                    new HttpReply.NoReply("no time left to call"),
                    patient.send(get(server.url()), Duration.ofNanos(nanos)));
            assertEquals(0, server.requests());
        }
    }

    @Test
    void anInterruptionAbandonsTheCallAndKeepsTheFlag() throws Exception {
        Thread caller = Thread.currentThread();
        try (BrokenServer server = new BrokenServer(HALF_BODY, Ending.SILENCE, caller::interrupt)) {
            HttpReply reply = patient.send(get(server.url()));
            assertTrue(Thread.interrupted());
            assertEquals(new HttpReply.NoReply("interrupted"), reply);
            assertTrue(server.clientClosed(1));
        }
    }

    @Test
    void theTimeoutMustBePositiveAndAtMostThreeSeconds() {
        assertEquals(Duration.ofSeconds(3), TimedHttpClient.MAX_TIMEOUT);
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(3).plusNanos(1))) {
            var rejection = assertThrows(IllegalArgumentException.class, () -> new TimedHttpClient(invalid));
            assertEquals("timeout must be > 0 and <= PT3S", rejection.getMessage());
        }
    }

    private static HttpRequest get(ServiceUrl url) {
        return HttpRequest.newBuilder(url.at("/")).build();
    }

    private static HttpRequest post(ServiceUrl url) {
        return HttpRequest.newBuilder(url.at("/")).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    }
}
