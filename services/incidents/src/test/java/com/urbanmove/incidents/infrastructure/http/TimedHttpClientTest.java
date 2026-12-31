package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.infrastructure.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.reply.HttpReply;
import com.urbanmove.incidents.infrastructure.http.reply.NoReply;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Una llamada HTTP: resultado, tiempo máximo y cierre de la conexión y del cliente, la única salida HTTP. */
@Timeout(20)
class TimedHttpClientTest {

    private static final Duration SHORT = Duration.ofMillis(500);
    private static final String HALF_BODY = "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nhalf";
    private static final int RETRANSMISSION_MILLIS = 2_500;

    private final TimedHttpClient patient = new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT);
    private final TimedHttpClient hasty = new TimedHttpClient(SHORT);

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 302, 401, 404, 407, 503})
    void anyCompleteReplyIsReceivedAfterOneCall(int status) {
        String body = status == 204 ? "" : "ñandú";
        Map<String, String> elsewhere = Map.of("Location", "/elsewhere");
        try (StubServer server = new StubServer(request -> new StubReply(status, elsewhere, body))) {
            assertEquals(new Received(status, body), patient.send(get(server.url())));
            assertEquals(1, server.requests().size());
            assertEquals(List.of(), server.requests().getFirst().header("Upgrade"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200 OK\r\nContent-", HALF_BODY})
    void aReplyThatNeverEndsIsAbandonedInTimeClosingItsConnection(String partialReply) throws Exception {
        try (BrokenServer server = new BrokenServer(partialReply, Ending.SILENCE)) {
            long start = System.nanoTime();
            assertEquals(new NoReply("no complete reply in 500 ms"), hasty.send(get(server.url())));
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
            assertInstanceOf(NoReply.class, patient.send(get(server.url())));
            assertInstanceOf(NoReply.class, patient.send(post(server.url())));
            assertEquals(2, server.requests());
        }
    }

    @Test
    void aRefusedConnectionIsNoReply() throws Exception {
        BrokenServer server = new BrokenServer("", Ending.CUT);
        server.close();
        HttpReply reply = patient.send(get(server.url()));
        assertTrue(assertInstanceOf(NoReply.class, reply).reason().contains("ConnectException"));
    }

    @Test
    void theAvailableTimeCanOnlyShortenTheCall() throws Exception {
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
            HttpRequest request = get(server.url());
            assertEquals(
                    new NoReply("no complete reply in 400 ms"),
                    patient.send(request, Duration.ofMillis(400)));
            assertEquals(new NoReply("no complete reply in 500 ms"), hasty.send(request, Duration.ofDays(1)));
            assertEquals(2, server.requests());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void nothingIsSentWithoutTimeLeft(long nanos) throws Exception {
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
            assertEquals(
                    new NoReply("no time left to call"),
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
            assertEquals(new NoReply("interrupted"), reply);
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

    /** Una conexión que no se llegó a establecer tampoco queda abierta después del tiempo máximo. */
    @Test
    void aServerThatAcceptsTooLateReceivesNothing() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            List<SocketChannel> others = fillQueueOf(server);
            URI url = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/");
            TimedHttpClient client = new TimedHttpClient(Duration.ofMillis(200));
            assertInstanceOf(NoReply.class, client.send(HttpRequest.newBuilder(url).build()));
            for (SocketChannel ignored : others) {
                server.accept().close();
            }
            server.setSoTimeout(RETRANSMISSION_MILLIS);
            assertThrows(SocketTimeoutException.class, server::accept);
        }
    }

    /** Cerrar el cliente abandona lo que esté en curso y no permite nada más. */
    @Test
    void closingAbandonsTheCallInProgressAndClosesItsConnection() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        try (BrokenServer server = new BrokenServer("", Ending.SILENCE, received::countDown)) {
            HttpRequest request = HttpRequest.newBuilder(server.url().base()).build();
            CompletableFuture<HttpReply> reply = CompletableFuture.supplyAsync(() -> patient.send(request));
            assertTrue(received.await(10, TimeUnit.SECONDS));
            long start = System.nanoTime();
            patient.close();
            assertInstanceOf(NoReply.class, reply.get(10, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - start < Duration.ofSeconds(1).toNanos());
            assertTrue(server.clientClosed(1));
            assertInstanceOf(NoReply.class, patient.send(request));
            assertEquals(1, server.requests());
        }
    }

    /** Otro cliente podría fijar antes la propiedad que evita las repeticiones. */
    @Test
    void noOtherClassUsesTheHttpClientOfTheJdk() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<String> users = files.filter(Files::isRegularFile)
                    .filter(TimedHttpClientTest::usesHttpClient)
                    .map(file -> file.getFileName().toString())
                    .toList();
            assertEquals(List.of("TimedHttpClient.java"), users);
        }
    }

    private static HttpRequest get(ServiceUrl url) {
        return HttpRequest.newBuilder(url.at("/")).build();
    }

    private static HttpRequest post(ServiceUrl url) {
        return HttpRequest.newBuilder(url.at("/")).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    }

    /** Conexiones aceptadas por el sistema hasta que la siguiente se queda esperando. */
    private static List<SocketChannel> fillQueueOf(ServerSocket server) throws IOException {
        List<SocketChannel> connected = new ArrayList<>();
        while (true) {
            SocketChannel channel = SocketChannel.open();
            try {
                channel.socket().connect(new InetSocketAddress(server.getInetAddress(), server.getLocalPort()), 200);
                connected.add(channel);
            } catch (SocketTimeoutException full) {
                channel.close();
                return connected;
            }
        }
    }

    private static boolean usesHttpClient(Path file) {
        try {
            String source = Files.readString(file);
            return source.contains("java.net.http.HttpClient") || source.contains("java.net.http.*")
                    || source.contains("java.net.HttpURLConnection") || source.contains(".openConnection(");
        } catch (IOException unreadable) {
            throw new IllegalStateException("Cannot read " + file, unreadable);
        }
    }
}
