package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.ADMIN_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.TECHNICIAN_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.USER_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.VALID_REPORT;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.json;
import static com.urbanmove.incidents.integration.HttpRelayScenario.awaitOpen;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.contract.AvailabilityReplies;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.contract.ServiceContract;
import com.urbanmove.incidents.infrastructure.config.IncidentsApplication;
import com.urbanmove.incidents.infrastructure.config.ServiceConfig;
import com.urbanmove.incidents.infrastructure.config.TestApplications;
import com.urbanmove.incidents.infrastructure.http.ListeningPort;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.integration.LocalStack.AwsCredentials;
import com.urbanmove.incidents.integration.LocalStack.TestTable;
import com.urbanmove.incidents.unit.PersistencePorts;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/** El servicio entero, arrancado con su configuración sobre LocalStack y con los demás servicios por HTTP. */
class IncidentsServiceIntegrationTest {

    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String RESOLUTION = "{\"resolution\": \"Private resolution.\"}";

    private final CountDownLatch relayReceived = new CountDownLatch(1);
    private final CountDownLatch lookupReceived = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    private final TestTable table = new TestTable("urbanmove-incidents-" + UUID.randomUUID());
    private final Queue<Runnable> beforeVehicles = new ConcurrentLinkedQueue<>();

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.ofService();

    @AutoClose
    private final StubMaintenance maintenance = new StubMaintenance();

    @AutoClose
    private final StubServer availability = new StubServer(this::answerVehicle);

    @AutoClose
    private final IncidentsApplication application = start();

    @Test
    void anIncidentIsReportedLinkedStartedAndResolvedOnce() {
        Call report = Call.post("/incidents", VALID_REPORT).as(USER_TOKEN);
        JsonNode created = send(201, report);
        String path = "/incidents/" + created.path("incidentId").asText();
        assertTrue(path.matches("/incidents/inc-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), path);

        JsonNode linked = awaitRelay(path, "LINKED");
        assertEquals(linked, send(200, report));
        assertEquals("mnt-1", linked.path("maintenanceOrderId").asText());
        Call start = Call.post(path + "/start", "").as(TECHNICIAN_TOKEN);
        assertEquals("usr-0102", send(200, start).path("technicianId").asText());
        Call resolve = Call.post(path + "/resolve", RESOLUTION).as(TECHNICIAN_TOKEN);
        JsonNode resolved = send(200, resolve);
        assertEquals("RESOLVED", resolved.path("status").asText());
        assertEquals(resolved, send(200, resolve));
        assertEquals(1, maintenance.createdOrders());
        assertEquals("RESOLVED", send(409, start.with("Idempotency-Key", CORRELATION_ID.toString()))
                .path("currentState").asText());
    }

    @Test
    void aFailedRelayIsSentAgainWhenAnAdministratorAsksForIt() {
        maintenance.replyWith(MaintenanceReplies.problem(400, "/problems/validation"));
        String path = report();
        JsonNode failed = awaitRelay(path, "FAILED");
        assertEquals(
                "maintenance refused the request: HTTP 400 /problems/validation",
                failed.path("maintenanceRelayLastError").asText());
        send(403, Call.post(path + "/retry-relay", "").as(TECHNICIAN_TOKEN));
        JsonNode queued = send(200, Call.post(path + "/retry-relay", "").as(ADMIN_TOKEN));
        assertEquals("PENDING", queued.path("maintenanceRelayStatus").asText());
        assertEquals("mnt-1", awaitRelay(path, "LINKED").path("maintenanceOrderId").asText());
    }

    @Test
    void eachServiceReceivesItsIdentityAndTheSameCorrelationId() throws Exception {
        JsonNode created = send(201, Call.post("/incidents", VALID_REPORT)
                .as(USER_TOKEN)
                .with("X-Correlation-Id", CORRELATION_ID.toString()));
        awaitRelay("/incidents/" + created.path("incidentId").asText(), "LINKED");
        ReceivedRequest lookup = availability.requests().getFirst();
        ServiceContract.AVAILABILITY.assertAccepts(lookup);
        assertEquals(List.of("Bearer " + USER_TOKEN), lookup.header("Authorization"));
        ReceivedRequest order = maintenance.requests().getFirst();
        String token = order.header("Authorization").getFirst().substring("Bearer ".length());
        assertEquals("svc-incidents", SignedJWT.parse(token).getJWTClaimsSet().getSubject());
        assertNotEquals(USER_TOKEN, token);
        for (ReceivedRequest request : List.of(lookup, order)) {
            assertEquals(List.of(CORRELATION_ID.toString()), request.header("X-Correlation-Id"));
        }
    }

    @Test
    void aUserSeesOnlyTheirOwnIncidents() {
        String path = report();
        String other = Tokens.of("usr-9999", "user");
        assertEquals(path, "/incidents/" + send(200, Call.get(path).as(USER_TOKEN)).path("incidentId").asText());
        send(403, Call.get(path).as(other));
        send(403, Call.get("/incidents?userId=usr-0007").as(other));
        assertEquals(0, send(200, Call.get("/incidents").as(other)).path("items").size());
        assertEquals(1, send(200, Call.get("/incidents").as(USER_TOKEN)).path("items").size());
        assertEquals(1, send(200, Call.get("/incidents?userId=usr-0007").as(TECHNICIAN_TOKEN)).path("items").size());
        send(404, Call.get("/incidents/inc-unknown").as(USER_TOKEN));
        send(404, Call.get("/incidents/inc-" + "a".repeat(3_000)).as(TECHNICIAN_TOKEN));
    }

    @Test
    void theServiceIsHealthyWithoutAToken() {
        JsonNode health = send(200, Call.get("/health"));
        assertEquals(
                "{\"dynamodb\":\"UP\",\"availability\":\"UP\",\"maintenance\":\"UP\"}",
                health.path("checks").toString());
    }

    @Test
    void nothingPrivateIsLoggedAndEveryLogOfARequestIsIdentified() {
        String path = report();
        awaitRelay(path, "LINKED");
        send(200, Call.post(path + "/start", "").as(TECHNICIAN_TOKEN));
        send(200, Call.post(path + "/resolve", RESOLUTION).as(TECHNICIAN_TOKEN));
        String rejected = report();
        send(200, Call.post(rejected + "/reject", "{\"reason\": \"Private reason.\"}").as(TECHNICIAN_TOKEN));
        List<ILoggingEvent> ofIncidents = logs.all().stream()
                .filter(event -> event.getKeyValuePairs() != null
                        && CapturedLogs.fieldsOf(event).containsKey("incidentId"))
                .toList();
        assertTrue(ofIncidents.size() >= 6, ofIncidents::toString);
        ofIncidents.forEach(event -> assertTrue(event.getMDCPropertyMap().containsKey("correlationId")));
        for (ILoggingEvent event : logs.all()) {
            String text = event.getFormattedMessage() + event.getKeyValuePairs() + event.getMDCPropertyMap();
            for (String secret : List.of("Bearer", "eyJ", "Broken brake", "Private", Tokens.SECRET.value())) {
                assertFalse(text.contains(secret), text);
            }
        }
    }

    @Test
    void theRequestAndTheRelayInProgressBothFinish() throws Exception {
        int port = application.port();
        maintenance.beforeReplying(() -> hold(relayReceived));
        String relayed = report();
        awaitOpen(relayReceived);
        beforeVehicles.add(() -> hold(lookupReceived));
        CompletableFuture<JsonNode> request = CompletableFuture.supplyAsync(
                () -> send(201, Call.post("/incidents", VALID_REPORT).as(USER_TOKEN)));
        awaitOpen(lookupReceived);

        Thread closing = Thread.ofPlatform().start(application::close);
        new ListeningPort(port).awaitClosed();
        assertFalse(request.isDone());
        assertTrue(closing.isAlive());
        released.countDown();
        String created = request.get(10, TimeUnit.SECONDS).path("incidentId").asText();
        assertTrue(closing.join(Duration.ofSeconds(8)));

        PersistencePorts ports = table.ports(Clock.systemUTC());
        assertInstanceOf(Queued.class, ports.stored(new IncidentId(created)).relay());
        String relayedId = relayed.substring("/incidents/".length());
        assertInstanceOf(Linked.class, ports.stored(new IncidentId(relayedId)).relay());
        assertEquals("Service stopped", logs.all().getLast().getFormattedMessage());
        assertTrue(logs.all().stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
    }

    @Test
    void closingTwiceIsHarmless() {
        application.close();
        application.close();
        assertTrue(logs.all().stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)));
    }

    private IncidentsApplication start() {
        AwsCredentials.useTestOnes();
        return TestApplications.startWithFastSweeps(ServiceConfig.fromEnvironment(Map.of(
                "PORT", "0",
                "AWS_ENDPOINT_URL", LocalStack.ENDPOINT.toString(),
                "DYNAMODB_TABLE", table.name(),
                "DYNAMODB_CREATE_TABLE", "true",
                "AVAILABILITY_URL", availability.url().base().toString(),
                "MAINTENANCE_URL", maintenance.url().base().toString(),
                "JWT_SECRET", Tokens.SECRET.value())));
    }

    private StubReply answerVehicle(ReceivedRequest request) {
        if (!beforeVehicles.isEmpty()) {
            beforeVehicles.remove().run();
        }
        return request.uri().getPath().equals("/health")
                ? StubReply.of(200, "{}")
                : AvailabilityReplies.vehicle("IN_USE");
    }

    private JsonNode send(int status, Call call) {
        var response = call.sendTo(application.port());
        assertEquals(status, response.statusCode(), response.body());
        return json(response.body());
    }

    /** Crea una incidencia y devuelve su ruta. */
    private String report() {
        JsonNode created = send(201, Call.post("/incidents", VALID_REPORT).as(USER_TOKEN));
        return "/incidents/" + created.path("incidentId").asText();
    }

    /** Espera a que el planificador deje el relé de la incidencia en un estado. */
    private JsonNode awaitRelay(String path, String status) {
        long start = System.nanoTime();
        JsonNode incident = read(path);
        while (!incident.path("maintenanceRelayStatus").asText().equals(status)) {
            assertTrue(System.nanoTime() - start < LIMIT.toNanos(), "Still " + incident);
            incident = read(path);
        }
        return incident;
    }

    private JsonNode read(String path) {
        return send(200, Call.get(path).as(TECHNICIAN_TOKEN));
    }

    private void hold(CountDownLatch received) {
        received.countDown();
        awaitOpen(released);
    }
}
