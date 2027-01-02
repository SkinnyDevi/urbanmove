package com.urbanmove.incidents.infrastructure.config;

import static com.urbanmove.incidents.integration.LocalStack.ENDPOINT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.contract.AvailabilityReplies;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.config.IncidentsApplication.Connections;
import com.urbanmove.incidents.infrastructure.config.IncidentsApplication.ServiceTiming;
import com.urbanmove.incidents.infrastructure.http.ListeningPort;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.http.reply.NoReply;
import com.urbanmove.incidents.infrastructure.in.http.ApiScenario;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import com.urbanmove.incidents.integration.LocalStack.AwsCredentials;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.ListTablesRequest;
import software.amazon.awssdk.services.dynamodb.model.ListTablesResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Arranque del servicio, que si falla a medias no deja nada abierto, y cierre aunque algo se quede atascado. */
class IncidentsApplicationTest {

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

    @Test
    void standardStartRelaysAnIncidentAndStopsCleanly() throws Exception {
        try (StubServer availability = new StubServer(request -> AvailabilityReplies.vehicle("IN_USE"));
                StubServer maintenance = new StubServer(request -> MaintenanceReplies.created("mnt-1"))) {
            ServiceConfig config = ServiceConfig.fromEnvironment(Map.of(
                    "PORT", "0",
                    "AWS_ENDPOINT_URL", ENDPOINT.toString(),
                    "DYNAMODB_TABLE", "urbanmove-incidents-" + UUID.randomUUID(),
                    "DYNAMODB_CREATE_TABLE", "true",
                    "AVAILABILITY_URL", availability.url().base().toString(),
                    "MAINTENANCE_URL", maintenance.url().base().toString(),
                    "JWT_SECRET", Tokens.SECRET.value()));
            try (IncidentsApplication application = IncidentsApplication.start(config)) {
                var created = Operations.REPORT.as(ApiScenario.USER_TOKEN).sendTo(application.port());
                assertEquals(201, created.statusCode(), created.body());
                String path = "/incidents/" + ApiScenario.json(created.body()).path("incidentId").asText();
                awaitLinked(application.port(), path);
            }
        }
        assertNoServerThreads();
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

    private void start(ServiceConfig config, ServiceTiming timing) {
        connections = Connections.open(config);
        IncidentsApplication.start(config, connections, timing).close();
    }

    private static void awaitLinked(int port, String path) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        String status = "";
        while (!status.equals("LINKED")) {
            assertTrue(System.nanoTime() < deadline, "Still " + status);
            var current = Call.get(path).as(ApiScenario.TECHNICIAN_TOKEN).sendTo(port);
            assertEquals(200, current.statusCode(), current.body());
            status = ApiScenario.json(current.body()).path("maintenanceRelayStatus").asText();
            if (!status.equals("LINKED")) {
                Thread.sleep(50);
            }
        }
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
            assertInstanceOf(NoReply.class, connections.http().send(request));
        }
    }

    private static void assertNoServerThreads() {
        List<String> alive = Thread.getAllStackTraces().keySet().stream()
                .map(Thread::getName)
                .filter(name -> name.startsWith("JettyServerThreadPool") || name.equals("maintenance-relay"))
                .toList();
        assertEquals(List.of(), alive);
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

    /** Docker mata el proceso a los 10 segundos, así que el cierre termina antes aunque nada responda. */
    @Nested
    class StuckShutdown {

        private static final Duration DOCKER_LIMIT = Duration.ofSeconds(10);
        private static final ServiceConfig CONFIG = ServiceConfig.fromEnvironment(Map.of(
                "PORT", "0",
                "AVAILABILITY_URL", "http://127.0.0.1:1",
                "MAINTENANCE_URL", "http://127.0.0.1:1",
                "JWT_SECRET", Tokens.SECRET.value()));

        private final StuckDynamoDb dynamo = new StuckDynamoDb();

        @AfterEach
        void release() {
            dynamo.releaseRequest();
            dynamo.releaseRelay();
        }

        @Test
        void standardClosingWaitFitsInsideDockerStopTimeout() {
            Duration closingWait = ServiceTiming.standard().sweeps().closingWait();
            assertEquals(Duration.ofSeconds(8), closingWait);
            assertTrue(closingWait.compareTo(DOCKER_LIMIT) < 0);
        }

        @Test
        void aStuckRequestAndAStuckRelayShareTheSameClosingWait() throws Exception {
            SweepTiming sweeps = new SweepTiming(Duration.ofMillis(50), Duration.ofSeconds(2));
            IncidentsApplication application =
                    startWithStuckRequest(new ServiceTiming(StartupWait.standard(), sweeps));
            assertTrue(dynamo.relayStuck.await(10, TimeUnit.SECONDS));
            assertClosesWithin(sweeps.closingWait(), Duration.ofMillis(3_800), application);
        }

        @Test
        void aStuckRequestAloneIsGivenTheWholeClosingWait() throws Exception {
            dynamo.releaseRelay();
            SweepTiming sweeps = new SweepTiming(Duration.ofHours(1), Duration.ofMillis(600));
            IncidentsApplication application =
                    startWithStuckRequest(new ServiceTiming(StartupWait.standard(), sweeps));
            assertClosesWithin(sweeps.closingWait(), Duration.ofMillis(2_500), application);
        }

        private IncidentsApplication startWithStuckRequest(ServiceTiming timing) throws InterruptedException {
            Connections connections = new Connections(new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT), dynamo);
            IncidentsApplication application = IncidentsApplication.start(CONFIG, connections, timing);
            int port = application.port();
            Thread.ofVirtual().start(() -> Operations.GET.as(ApiScenario.USER_TOKEN).sendTo(port));
            assertTrue(dynamo.requestStuck.await(10, TimeUnit.SECONDS));
            return application;
        }

        private void assertClosesWithin(Duration shortest, Duration longest, IncidentsApplication application) {
            long start = System.nanoTime();
            application.close();
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(elapsed.compareTo(shortest) >= 0, elapsed::toString);
            assertTrue(elapsed.compareTo(longest) < 0, elapsed::toString);
            assertEquals(0, dynamo.closed.getCount());
        }
    }

    /** DynamoDB que se queda atascado, sin atender interrupciones, tanto en las peticiones como en el relé. */
    private static final class StuckDynamoDb implements DynamoDbClient {

        final CountDownLatch requestStuck = new CountDownLatch(1);
        final CountDownLatch relayStuck = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        private final CountDownLatch requestReleased = new CountDownLatch(1);
        private final CountDownLatch relayReleased = new CountDownLatch(1);

        @Override
        public ListTablesResponse listTables(ListTablesRequest request) {
            return ListTablesResponse.builder().build();
        }

        @Override
        public GetItemResponse getItem(GetItemRequest request) {
            requestStuck.countDown();
            waitIgnoringInterruptions(requestReleased);
            return GetItemResponse.builder().build();
        }

        @Override
        public QueryResponse query(QueryRequest request) {
            relayStuck.countDown();
            waitIgnoringInterruptions(relayReleased);
            return QueryResponse.builder().build();
        }

        void releaseRequest() {
            requestReleased.countDown();
        }

        /** Antes de arrancar, hace que el relé no llegue a atascarse. */
        void releaseRelay() {
            relayReleased.countDown();
        }

        private static void waitIgnoringInterruptions(CountDownLatch released) {
            boolean finished = false;
            while (!finished) {
                try {
                    released.await();
                    finished = true;
                } catch (InterruptedException ignored) {
                    finished = false;
                }
            }
        }

        @Override
        public String serviceName() {
            return SERVICE_NAME;
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }
}
