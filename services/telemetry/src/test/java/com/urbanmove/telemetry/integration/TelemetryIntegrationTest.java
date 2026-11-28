package com.urbanmove.telemetry.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** El servicio completo contra DynamoDB, SNS y SQS en LocalStack. */
class TelemetryIntegrationTest extends TelemetryTestSupport {
    private static final String ADMIN = token("admin");

    @Test
    void healthReportsItsDependencies() {
        JsonNode checks = json(get("/health", null)).get("checks");

        assertEquals("UP", checks.get("dynamodb").asText());
        assertEquals("UP", checks.get("sns").asText());
        assertEquals("UP", checks.get("sqs").asText());
    }

    @Test
    void theLocalFleetIsSeededWithoutReadings() {
        JsonNode vehicle = json(get("/telemetry/vehicles/veh-0004", token("maintenance")));

        assertEquals("las-canteras", vehicle.get("zoneId").asText());
        assertTrue(vehicle.get("batteryLevel").isNull());
        assertEquals("NORMAL", vehicle.get("batteryAlert").asText());
    }

    @Test
    void aBatchIsStoredAndTheLowBatteryIsPublishedOnce() {
        String id = registeredVehicle("tafira");
        Instant t = Instant.parse("2026-11-20T10:00:00Z");

        JsonNode results = json(readings(reading(id, t, 40, 10.0), reading(id, t.plusSeconds(60), 12, 10.4),
                reading(id, t.plusSeconds(120), 9, 10.8))).get("results");

        assertEquals("APPLIED", results.get(0).get("outcome").asText());
        assertEquals("BATTERY_LOW_REPORTED", results.get(1).get("outcome").asText());
        assertEquals("APPLIED", results.get(2).get("outcome").asText());
        JsonNode event = awaitEvents(id, 1).get(0);
        assertEquals("VehicleBatteryLow", event.get("eventType").asText());
        assertEquals(12, event.at("/payload/batteryLevel").asInt());
        assertEquals("tafira", event.at("/payload/zoneId").asText());
        pause(1500);
        assertEquals(1, eventsSoFar(id).size(), "una sola alerta");

        JsonNode vehicle = json(get("/telemetry/vehicles/" + id, ADMIN));
        assertEquals(9, vehicle.get("batteryLevel").asInt());
        assertEquals("LOW_REPORTED", vehicle.get("batteryAlert").asText());
        assertEquals(10.8, vehicle.get("odometerKm").asDouble());
    }

    @Test
    void resendingABatchIsHarmless() {
        String id = registeredVehicle("tafira");
        Map<String, Object> reading = reading(id, Instant.parse("2026-11-20T10:00:00Z"), 5, 1.0);
        readings(reading);

        JsonNode again = json(readings(reading)).get("results");

        assertEquals("OUT_OF_ORDER", again.get(0).get("outcome").asText());
        pause(1500);
        assertEquals(1, eventsSoFar(id).size());
    }

    @Test
    void rideFinishedAndReturnToServiceUpdateTheCounters() {
        String id = registeredVehicle("tafira");
        publish(example("RideFinished", id));
        awaitTelemetry(id, v -> v.get("ridesSinceService").asInt() == 1);
        assertEquals("mesa-y-lopez", json(get("/telemetry/vehicles/" + id, ADMIN)).get("zoneId").asText());

        publish(example("VehicleReturnedToService", id));

        JsonNode vehicle = awaitTelemetry(id, v -> !v.get("lastServiceAt").isNull());
        assertEquals(0, vehicle.get("ridesSinceService").asInt());
    }

    @Test
    void relocationMovesTheVehiclesToTheTargetZone() {
        String id = registeredVehicle("las-canteras");
        var event = example("RelocationOrderCompleted", id);
        ((com.fasterxml.jackson.databind.node.ObjectNode) event.get("payload")).putArray("vehicleIds").add(id);

        publish(event);

        assertEquals("tafira", awaitTelemetry(id, v -> v.get("zoneId").asText().equals("tafira"))
                .get("zoneId").asText());
    }

    @Test
    void theZoneListShowsTheLowestBatteriesFirstAndPaginates() {
        String zone = "zona-" + UUID.randomUUID().toString().substring(0, 8);
        Instant t = Instant.parse("2026-11-20T10:00:00Z");
        List<Integer> batteries = List.of(70, 30, 90, 30, 50);
        for (int battery : batteries) {
            readings(reading(registeredVehicle(zone), t, battery, 1.0));
        }

        JsonNode first = json(get("/telemetry/vehicles?zoneId=" + zone + "&limit=3", ADMIN));
        JsonNode second = json(get("/telemetry/vehicles?zoneId=" + zone + "&limit=3&cursor="
                + first.get("nextCursor").asText(), ADMIN));
        JsonNode low = json(get("/telemetry/vehicles?zoneId=" + zone + "&batteryBelow=51&limit=1", ADMIN));
        JsonNode lowNext = json(get("/telemetry/vehicles?zoneId=" + zone + "&batteryBelow=51&limit=10&cursor="
                + low.get("nextCursor").asText(), ADMIN));

        assertEquals(List.of(30, 30, 50), levels(first));
        assertEquals(List.of(70, 90), levels(second));
        assertTrue(second.get("nextCursor").isNull());
        assertEquals(List.of(30), levels(low));
        assertEquals(List.of(30, 50), levels(lowNext));
    }

    @Test
    void invalidBatchesAreRejected() {
        String id = registeredVehicle("tafira");
        Map<String, Object> bad = reading(id, Instant.parse("2026-11-20T10:00:00Z"), 150, 1.0);

        HttpResponse<String> response = post("/telemetry/readings", ADMIN, Map.of("readings", List.of(bad)));

        assertEquals(400, response.statusCode());
        assertEquals(400, post("/telemetry/readings", ADMIN, Map.of("readings", List.of())).statusCode());
        assertEquals(400, post("/telemetry/readings", ADMIN, Map.of()).statusCode());
    }

    @Test
    void securityAndErrors() {
        Map<String, Object> body = Map.of("readings", List.of(reading("veh-0004", Instant.now(), 50, 1.0)));
        assertEquals(401, post("/telemetry/readings", null, body).statusCode());
        assertEquals(403, post("/telemetry/readings", token("maintenance"), body).statusCode());
        assertEquals(403, get("/telemetry/vehicles/veh-0004", token("user")).statusCode());
        assertEquals(404, get("/telemetry/vehicles/veh-missing", ADMIN).statusCode());
        assertEquals(400, get("/telemetry/vehicles", ADMIN).statusCode(), "zoneId es obligatorio");
    }

    @Test
    void aMalformedEventEndsInTheDlq() {
        String marker = "malformed-" + UUID.randomUUID();

        publish("{\"eventType\":\"RideFinished\",\"note\":\"" + marker + "\"}", "RideFinished");

        assertTrue(awaitInDlq(marker));
    }

    private static List<Integer> levels(JsonNode page) {
        List<Integer> levels = new java.util.ArrayList<>();
        page.get("items").forEach(item -> levels.add(item.get("batteryLevel").asInt()));
        return levels;
    }
}
