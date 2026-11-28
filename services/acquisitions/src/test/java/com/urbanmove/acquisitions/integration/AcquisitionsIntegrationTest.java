package com.urbanmove.acquisitions.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** El servicio completo contra DynamoDB y SNS en LocalStack y un zones falso. */
class AcquisitionsIntegrationTest extends AcquisitionsTestSupport {
    private static final String ADMIN = token("admin");

    @Test
    void healthReportsItsDependencies() {
        JsonNode checks = json(get("/health", null)).get("checks");

        assertEquals("UP", checks.get("dynamodb").asText());
        assertEquals("UP", checks.get("sns").asText());
        assertEquals("UP", checks.get("zones").asText());
    }

    @Test
    void aPurchasePublishesOneVehiclePurchasedPerVehicle() {
        HttpResponse<String> response = post("/acquisitions", ADMIN, body(3, "tafira"));

        assertEquals(201, response.statusCode());
        JsonNode acquisition = json(response);
        assertEquals("/acquisitions/" + acquisition.get("acquisitionId").asText(),
                response.headers().firstValue("Location").orElseThrow());
        assertEquals("usr-admin-it", acquisition.get("registeredBy").asText());
        List<String> ids = vehicleIds(acquisition);
        assertEquals(3, new HashSet<>(ids).size());
        List<JsonNode> events = eventsFor(ids, 3);
        assertTrue(events.stream().allMatch(e -> e.get("source").asText().equals("urbanmove.acquisitions")));
        assertTrue(events.stream().allMatch(e -> e.at("/payload/initialZoneId").asText().equals("tafira")));
        assertEquals(Set.of(response.headers().firstValue("X-Correlation-Id").orElseThrow()),
                Set.copyOf(events.stream().map(e -> e.get("correlationId").asText()).toList()));
    }

    @Test
    void theAdminTokenIsForwardedToZones() {
        post("/acquisitions", ADMIN, body(1, "triana"));

        assertTrue(ZONES.authorizations().contains("Bearer " + ADMIN));
    }

    @Test
    void repeatingThePurchaseDoesNotBuyTwice() {
        String key = UUID.randomUUID().toString();
        JsonNode first = json(request("POST", "/acquisitions", ADMIN, body(2, "tafira"), key));

        HttpResponse<String> again = request("POST", "/acquisitions", ADMIN, body(2, "tafira"), key);

        assertEquals(200, again.statusCode());
        assertEquals(first.get("acquisitionId").asText(), json(again).get("acquisitionId").asText());
        eventsFor(vehicleIds(first), 2);
        pause(1500);
        List<JsonNode> events = eventsFor(vehicleIds(first), 2);
        assertEquals(2, events.stream().map(e -> e.get("eventId").asText()).distinct().count(),
                "la repetición no crea eventos nuevos (el outbox puede entregar el mismo eventId dos veces)");
        assertEquals(2, events.stream().map(e -> e.at("/payload/vehicleId").asText()).distinct().count());
        assertEquals(409, request("POST", "/acquisitions", ADMIN, body(5, "tafira"), key).statusCode());
    }

    @Test
    void anUnknownZoneIsRejected() {
        HttpResponse<String> response = post("/acquisitions", ADMIN, body(2, "tafra"));

        assertEquals(400, response.statusCode());
        assertEquals("initialZoneId", json(response).at("/errors/0/field").asText());
    }

    @Test
    void withZonesDownThePurchaseCanBeRepeatedLater() {
        String key = UUID.randomUUID().toString();
        ZONES.down(true);
        try {
            HttpResponse<String> down = request("POST", "/acquisitions", ADMIN, body(1, "tafira"), key);
            assertEquals(503, down.statusCode());
            assertEquals("/problems/dependency-unavailable", json(down).get("type").asText());
        } finally {
            ZONES.down(false);
        }

        assertEquals(201, request("POST", "/acquisitions", ADMIN, body(1, "tafira"), key).statusCode());
    }

    @Test
    void theListShowsTheNewestFirstAndPaginates() {
        String older = json(post("/acquisitions", ADMIN, body(1, "tafira"))).get("acquisitionId").asText();
        pause(20);
        String newer = json(post("/acquisitions", ADMIN, body(1, "tafira"))).get("acquisitionId").asText();

        JsonNode first = json(get("/acquisitions?limit=1", ADMIN));
        JsonNode second = json(get("/acquisitions?limit=1&cursor=" + first.get("nextCursor").asText(), ADMIN));

        assertEquals(newer, first.at("/items/0/acquisitionId").asText());
        assertEquals(older, second.at("/items/0/acquisitionId").asText());
        assertEquals(older, json(get("/acquisitions/" + older, ADMIN)).get("acquisitionId").asText());
    }

    @Test
    void invalidRequests() {
        assertEquals(400, post("/acquisitions", ADMIN, Map.of("vehicleType", "TRAIN")).statusCode());
        Map<String, Object> future = new java.util.HashMap<>(body(1, "tafira"));
        future.put("purchaseDate", "2999-01-01");
        assertEquals(400, post("/acquisitions", ADMIN, future).statusCode());
        Map<String, Object> tooMany = new java.util.HashMap<>(body(1, "tafira"));
        tooMany.put("quantity", 51);
        assertEquals(400, post("/acquisitions", ADMIN, tooMany).statusCode());
        assertEquals(400, request("POST", "/acquisitions", ADMIN, body(1, "tafira"), null).statusCode());
    }

    @Test
    void securityAndUnknownAcquisitions() {
        assertEquals(401, post("/acquisitions", null, body(1, "tafira")).statusCode());
        assertEquals(403, post("/acquisitions", token("maintenance"), body(1, "tafira")).statusCode());
        assertEquals(404, get("/acquisitions/acq-missing", ADMIN).statusCode());
    }
}
