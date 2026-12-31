package com.urbanmove.incidents.infrastructure.health;

import static com.urbanmove.incidents.contract.ServiceContract.INCIDENTS;
import static com.urbanmove.incidents.integration.LocalStack.DYNAMO;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.infrastructure.aws.AwsClients;
import com.urbanmove.incidents.infrastructure.health.HealthCheck.ProbeResult;
import com.urbanmove.incidents.infrastructure.http.BrokenServer;
import com.urbanmove.incidents.infrastructure.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.in.http.ApiScenario;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.integration.LocalStack.AwsCredentials;
import io.javalin.http.Context;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

/** `/health` real por HTTP con las dependencias que ponga cada test. */
class HealthCheckHandlerTest extends ApiScenario {

    private static final Duration LIMIT = Duration.ofSeconds(2);
    private static final Duration MARGIN = Duration.ofMillis(800);

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(HealthCheckHandler.class.getPackage());

    @AutoClose
    private final TimedHttpClient http = new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT);

    private volatile HealthCheckHandler handler = new HealthCheckHandler("incidents-service", List.of());

    /** Dependencias que aceptan la conexión y no terminan de contestar. */
    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nhalf"})
    void allTogetherTakeTwoSecondsAndTheirConnectionsAreClosed(String partialReply) throws Exception {
        AwsCredentials.useTestOnes();
        try (BrokenServer dynamo = new BrokenServer(partialReply, Ending.SILENCE);
                BrokenServer services = new BrokenServer(partialReply, Ending.SILENCE);
                DynamoDbClient client = new AwsClients("us-east-1", Optional.of(dynamo.url().base())).dynamoDb()) {
            long start = System.nanoTime();
            HttpResponse<String> response = healthWith(
                    new DynamoDbHealthCheck(client, "incidents"),
                    service("availability", services.url()),
                    service("maintenance", services.url()));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertEquals(503, response.statusCode());
            assertTrue(elapsed.compareTo(LIMIT.plus(MARGIN)) < 0, elapsed::toString);
            assertTrue(services.clientClosed(2));
            assertTrue(dynamo.clientClosed(dynamo.requests()));
            assertEquals(3, logs.all().size());
        }
    }

    @Test
    void aStuckCheckIsInterruptedWithoutHidingTheOthers() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        HealthCheck stuck = new FakeCheck("stuck", () -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException abandoned) {
                interrupted.countDown();
            }
            return new ProbeResult.Up();
        });
        HttpResponse<String> response = healthWith(stuck, new FakeCheck("quick", ProbeResult.Up::new));
        assertEquals("{\"stuck\":\"DOWN\",\"quick\":\"UP\"}", json(response.body()).path("checks").toString());
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertEquals("stuck: no answer in 2000 ms", reasonOf(logs.next()));
    }

    @Test
    void theChecksRunAtTheSameTime() {
        CountDownLatch everyoneStarted = new CountDownLatch(3);
        List<String> names = List.of("one", "two", "three");
        HealthCheck[] checks = names.stream()
                .map(name -> new FakeCheck(name, () -> meetAt(everyoneStarted)))
                .toArray(HealthCheck[]::new);
        assertEquals(200, healthWith(checks).statusCode());
        assertEquals(List.of(), logs.all());
    }

    /** Una tabla que existe solo sirve si está activa. */
    @ParameterizedTest
    @EnumSource(names = "UNKNOWN_TO_SDK_VERSION", mode = EnumSource.Mode.EXCLUDE)
    void onlyAnActiveTableIsUp(TableStatus status) {
        ProbeResult expected = status == TableStatus.ACTIVE
                ? new ProbeResult.Up()
                : new ProbeResult.Down("table is " + status);
        assertEquals(expected, new DynamoDbHealthCheck(new TableIn(status), "incidents").probe(UUID.randomUUID()));
    }

    @Override
    protected void checkHealth(Context ctx) {
        try {
            handler.handle(ctx);
        } catch (InterruptedException stopped) {
            throw new IllegalStateException(stopped);
        }
    }

    /** Respuesta de `/health`, ya validada contra el contrato. */
    private HttpResponse<String> healthWith(HealthCheck... checks) {
        handler = new HealthCheckHandler("incidents-service", List.of(checks));
        HttpResponse<String> response = send(Call.get("/health"));
        INCIDENTS.assertDeclares("GET", "/health", response);
        return response;
    }

    private HealthCheck service(String name, ServiceUrl url) {
        return new HttpServiceHealthCheck(name, http, url);
    }

    private static ProbeResult meetAt(CountDownLatch everyoneStarted) {
        everyoneStarted.countDown();
        try {
            everyoneStarted.await();
            return new ProbeResult.Up();
        } catch (InterruptedException alone) {
            return new ProbeResult.Down("alone");
        }
    }

    private static String reasonOf(ILoggingEvent event) {
        return CapturedLogs.fieldsOf(event).get("dependency") + ": " + CapturedLogs.fieldsOf(event).get("reason");
    }

    /** Cada combinación de dependencias, con DynamoDB en LocalStack y los servicios por HTTP. */
    @Nested
    class RealDependencies {

        private static final String TABLE = "urbanmove-incidents-" + UUID.randomUUID();
        private static final String MISSING = "urbanmove-incidents-" + UUID.randomUUID();

        @AutoClose
        private final StubServer healthy = new StubServer(request -> StubReply.of(200, "{}"));

        @AutoClose
        private final StubServer failing = new StubServer(request -> StubReply.of(503, "private"));

        @BeforeAll
        static void createTable() {
            new IncidentsTable(DYNAMO, TABLE).createIfMissing();
        }

        @ParameterizedTest
        @CsvSource({
            "UP, UP, UP, 200", "UP, UP, DOWN, 200", "UP, DOWN, UP, 200", "UP, DOWN, DOWN, 200",
            "DOWN, UP, UP, 503", "DOWN, UP, DOWN, 503", "DOWN, DOWN, UP, 503", "DOWN, DOWN, DOWN, 503"
        })
        void onlyDynamoDbMakesTheServiceUnhealthy(
                String dynamodb, String availability, String maintenance, int status) {
            HttpResponse<String> response = healthWith(
                    new DynamoDbHealthCheck(DYNAMO, isUp(dynamodb) ? TABLE : MISSING),
                    service("availability", (isUp(availability) ? healthy : failing).url()),
                    service("maintenance", (isUp(maintenance) ? healthy : failing).url()));
            assertEquals(status, response.statusCode());
            JsonNode expected = json("""
                    {"status": "%s", "service": "incidents-service",
                     "checks": {"dynamodb": "%s", "availability": "%s", "maintenance": "%s"}}
                    """.formatted(status == 200 ? "UP" : "DOWN", dynamodb, availability, maintenance));
            assertEquals(expected, json(response.body()));
            long down = List.of(dynamodb, availability, maintenance).stream().filter(state -> !isUp(state)).count();
            assertEquals(down, logs.all().size());
        }

        @Test
        void theReasonIsLoggedWithTheCorrelationIdButNotReturned() throws Exception {
            HttpResponse<String> response =
                    healthWith(new DynamoDbHealthCheck(DYNAMO, MISSING), service("availability", failing.url()));
            String correlationId = response.headers().firstValue("X-Correlation-Id").orElseThrow();
            ILoggingEvent table = logs.next();
            ILoggingEvent service = logs.next();
            for (ILoggingEvent event : List.of(table, service)) {
                assertEquals(Level.WARN, event.getLevel());
                assertEquals(correlationId, event.getMDCPropertyMap().get("correlationId"));
            }
            assertTrue(reasonOf(table).startsWith("dynamodb: "), reasonOf(table));
            assertTrue(reasonOf(table).contains("ResourceNotFoundException"), reasonOf(table));
            assertEquals("availability: HTTP 503", reasonOf(service));
            assertEquals(
                    "{\"status\":\"DOWN\",\"service\":\"incidents-service\","
                            + "\"checks\":{\"dynamodb\":\"DOWN\",\"availability\":\"DOWN\"}}",
                    response.body());
        }

        @Test
        void theOtherServicesReceiveTheCorrelationIdOnTheirHealthPath() {
            HttpResponse<String> response = healthWith(service("maintenance", healthy.url()));
            assertEquals(1, healthy.requests().size());
            assertEquals("GET /health", healthy.requests().getFirst().method() + " "
                    + healthy.requests().getFirst().uri());
            assertEquals(
                    response.headers().allValues("X-Correlation-Id"),
                    healthy.requests().getFirst().header("X-Correlation-Id"));
        }

        @ParameterizedTest
        @ValueSource(ints = {201, 204, 302, 401, 404, 500})
        void anythingButA200IsDown(int status) {
            try (StubServer server = new StubServer(request -> StubReply.of(status, ""))) {
                JsonNode health = json(healthWith(service("maintenance", server.url())).body());
                assertEquals("DOWN", health.path("checks").path("maintenance").asText());
            }
        }

        private static boolean isUp(String state) {
            return state.equals("UP");
        }
    }

    /** Dependencia crítica que hace lo que diga el test. */
    private record FakeCheck(String name, Supplier<ProbeResult> work) implements HealthCheck {

        @Override
        public boolean critical() {
            return true;
        }

        @Override
        public ProbeResult probe(UUID correlationId) {
            return work.get();
        }
    }

    /** DynamoDB con la tabla en un estado fijo. */
    private record TableIn(TableStatus status) implements DynamoDbClient {

        @Override
        public DescribeTableResponse describeTable(DescribeTableRequest request) {
            assertEquals("incidents", request.tableName());
            return DescribeTableResponse.builder().table(table -> table.tableStatus(status)).build();
        }

        @Override
        public String serviceName() {
            return SERVICE_NAME;
        }

        @Override
        public void close() {
            throw new UnsupportedOperationException("The check does not own the client");
        }
    }
}
