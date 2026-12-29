package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.TECHNICIAN_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.USER_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.VALID_REPORT;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.IncidentSamples;
import com.urbanmove.incidents.api.AwsCredentials;
import com.urbanmove.incidents.contract.AvailabilityReplies;
import com.urbanmove.incidents.infrastructure.config.IncidentsApplication;
import com.urbanmove.incidents.infrastructure.config.ServiceConfig;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import java.time.Duration;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AutoClose;

/** El servicio entero, arrancado con su configuración sobre LocalStack y con los demás servicios por HTTP. */
abstract class ServiceScenario {

    private static final Duration LIMIT = Duration.ofSeconds(20);

    final TestTable table = new TestTable("urbanmove-incidents-" + UUID.randomUUID());
    final Queue<Runnable> beforeVehicles = new ConcurrentLinkedQueue<>();

    @AutoClose
    final CapturedLogs logs = CapturedLogs.of(IncidentSamples.class.getPackage());

    @AutoClose
    final StubMaintenance maintenance = new StubMaintenance();

    @AutoClose
    final StubServer availability = new StubServer(this::answerVehicle);

    @AutoClose
    final IncidentsApplication application = start();

    private IncidentsApplication start() {
        AwsCredentials.useTestOnes();
        return IncidentsApplication.start(ServiceConfig.fromEnvironment(Map.of(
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

    JsonNode send(int status, Call call) {
        var response = call.sendTo(application.port());
        assertEquals(status, response.statusCode(), response.body());
        return json(response.body());
    }

    /** Crea una incidencia y devuelve su ruta. */
    String report() {
        JsonNode created = send(201, Call.post("/incidents", VALID_REPORT).as(USER_TOKEN));
        return "/incidents/" + created.path("incidentId").asText();
    }

    /** Espera a que el planificador deje el relé de la incidencia en un estado. */
    JsonNode awaitRelay(String path, String status) {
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
}
