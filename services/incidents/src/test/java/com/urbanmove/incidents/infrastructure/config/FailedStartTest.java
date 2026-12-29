package com.urbanmove.incidents.infrastructure.config;

import static com.urbanmove.incidents.integration.LocalStack.ENDPOINT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.api.AwsCredentials;
import com.urbanmove.incidents.api.Tokens;
import com.urbanmove.incidents.http.ListeningPort;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.in.scheduling.SweepTiming;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkException;

/** Un arranque que falla a medias no deja nada abierto. */
class FailedStartTest {

    private static final StubReply NOT_READY = StubReply.of(503, "");
    private static final StubReply NO_TABLES = StubReply.of(200, "{\"TableNames\": []}");
    private static final SweepTiming SWEEPS = SweepTiming.standard();
    private static final int CALLS_UNTIL_READY = 20;
    private static final StartupWait SHORT_WAIT = waitOf(Duration.ofMillis(200));
    private static final StartupWait PATIENT_WAIT = waitOf(Duration.ofMinutes(1));

    private Connections connections;

    @BeforeEach
    void useTestCredentials() {
        AwsCredentials.useTestOnes();
    }

    @Test
    void anAbsentDynamoDbClosesTheConnections() throws IOException {
        int port = freePort();
        ServiceConfig config = config(port, URI.create("http://127.0.0.1:1"), "false");
        assertThrows(SdkException.class, () -> start(config, new ServiceTiming(SHORT_WAIT, SWEEPS)));
        assertClosed(port);
    }

    @Test
    void aBusyPortClosesTheConnections() throws IOException {
        try (ServerSocket busy = new ServerSocket(0)) {
            ServiceConfig config = config(busy.getLocalPort(), ENDPOINT, "true");
            assertThrows(RuntimeException.class, () -> start(config, new ServiceTiming(SHORT_WAIT, SWEEPS)));
        }
        assertConnectionsClosed();
        assertNoServerThreads();
    }

    /** Una pausa que no cabe en nanosegundos hace fallar al planificador, lo último que se arranca. */
    @Test
    void aFailedSchedulerClosesTheServerToo() throws IOException {
        int port = freePort();
        SweepTiming impossible = new SweepTiming(Duration.ofSeconds(Long.MAX_VALUE), Duration.ofSeconds(1));
        ServiceConfig config = config(port, ENDPOINT, "true");
        assertThrows(ArithmeticException.class, () -> start(config, new ServiceTiming(SHORT_WAIT, impossible)));
        assertClosed(port);
    }

    private void start(ServiceConfig config, ServiceTiming timing) {
        connections = Connections.open(config);
        IncidentsApplication.start(config, connections, timing).close();
    }

    private void assertClosed(int port) {
        assertFalse(new ListeningPort(port).accepts());
        assertConnectionsClosed();
        assertNoServerThreads();
    }

    private void assertConnectionsClosed() {
        assertThrows(RejectedExecutionException.class, () -> connections.dynamo().listTables());
        try (StubServer working = new StubServer(request -> NO_TABLES)) {
            HttpRequest request = HttpRequest.newBuilder(working.url().base()).build();
            assertInstanceOf(HttpReply.NoReply.class, connections.http().send(request));
        }
    }

    private static void assertNoServerThreads() {
        List<String> alive = Thread.getAllStackTraces().keySet().stream()
                .map(Thread::getName)
                .filter(name -> name.startsWith("JettyServerThreadPool") || name.equals("maintenance-relay"))
                .toList();
        assertEquals(List.of(), alive);
    }

    @Test
    void theServiceStartsOnlyWhenDynamoDbAnswers() throws IOException {
        ListeningPort port = new ListeningPort(freePort());
        AtomicInteger calls = new AtomicInteger();
        AtomicBoolean startedTooSoon = new AtomicBoolean();
        try (StubServer late = new StubServer(request -> {
            startedTooSoon.compareAndSet(false, calls.get() < CALLS_UNTIL_READY && port.accepts());
            return calls.incrementAndGet() < CALLS_UNTIL_READY ? NOT_READY : NO_TABLES;
        })) {
            ServiceConfig config = config(port.number(), late.url().base(), "false");
            connections = Connections.open(config);
            try (IncidentsApplication application =
                    IncidentsApplication.start(config, connections, new ServiceTiming(PATIENT_WAIT, SWEEPS))) {
                assertTrue(calls.get() >= CALLS_UNTIL_READY);
                assertFalse(startedTooSoon.get());
                assertTrue(new ListeningPort(application.port()).accepts());
            }
        }
    }

    private static ServiceConfig config(int port, URI dynamo, String createTable) {
        return ServiceConfig.fromEnvironment(Map.of(
                "PORT", String.valueOf(port),
                "AWS_ENDPOINT_URL", dynamo.toString(),
                "DYNAMODB_TABLE", "urbanmove-incidents-" + UUID.randomUUID(),
                "DYNAMODB_CREATE_TABLE", createTable,
                "AVAILABILITY_URL", "http://127.0.0.1:1",
                "MAINTENANCE_URL", "http://127.0.0.1:1",
                "JWT_SECRET", Tokens.SECRET.value()));
    }

    private static StartupWait waitOf(Duration limit) {
        return new StartupWait(limit, Duration.ofMillis(10), Duration.ofMillis(50), longest -> longest);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
