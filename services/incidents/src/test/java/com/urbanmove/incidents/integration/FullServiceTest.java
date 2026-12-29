package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.ADMIN_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.TECHNICIAN_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.USER_TOKEN;
import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.VALID_REPORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.contract.MaintenanceReplies;
import com.urbanmove.incidents.contract.ServiceContract;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Recorridos completos por HTTP, con el planificador y todos los adaptadores reales. */
class FullServiceTest extends ServiceScenario {

    private static final String RESOLUTION = "{\"resolution\": \"Private resolution.\"}";

    @Test
    void anIncidentIsReportedLinkedStartedAndResolvedOnce() {
        Call report = Call.post("/incidents", VALID_REPORT).as(USER_TOKEN);
        JsonNode created = send(201, report);
        String path = "/incidents/" + created.path("incidentId").asText();
        assertTrue(path.matches("/incidents/inc-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), path);
        assertEquals(created, send(200, report));

        JsonNode linked = awaitRelay(path, "LINKED");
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
}
