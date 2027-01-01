package com.urbanmove.reservations.contract;

import static com.urbanmove.reservations.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.reservations.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.reservations.infrastructure.config.ReservationsApplication;
import com.urbanmove.reservations.infrastructure.config.RuntimeComponents;
import com.urbanmove.reservations.infrastructure.config.ServiceConfig;
import com.urbanmove.reservations.integration.ReservationsApiTestSupport;
import com.urbanmove.reservations.unit.MutableClock;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Valida respuestas reales HTTP y los 3 eventos reales recibidos por SQS frente a `reservations.yaml` y AsyncAPI. */
class ReservationsContractTest extends ReservationsApiTestSupport {

    @Test
    void healthMatchesContract() {
        assertResponseMatchesContract("GET", "/health", get("/health", null));
    }

    @Test
    void fullLifecycleAndPublishedEventsMatchOpenApiAndAsyncApiContracts() {
        String userA = newUserId();
        String userB = newUserId();
        String veh1 = newVehicleId();
        String veh2 = newVehicleId();
        AVAILABILITY.putVehicle(veh1, "SCOOTER", "tafira", "AVAILABLE");
        AVAILABILITY.putVehicle(veh2, "BIKE", "triana", "AVAILABLE");

        String tokenA = userToken(userA);
        String tokenB = userToken(userB);
        String maintToken = maintenanceToken();
        String adminJwt = adminToken();

        // POST /reservations -> 201 + 200 replay
        String createKey = UUID.randomUUID().toString();
        HttpResponse<String> created = post("/reservations", tokenA, createKey, Map.of("vehicleId", veh1));
        assertEquals(201, created.statusCode(), created.body());
        assertResponseMatchesContract("POST", "/reservations", created);
        String resId = json(created).get("reservationId").asText();

        HttpResponse<String> replayed = post("/reservations", tokenA, createKey, Map.of("vehicleId", veh1));
        assertEquals(200, replayed.statusCode(), replayed.body());
        assertResponseMatchesContract("POST", "/reservations", replayed);

        // Evento real VehicleReserved en SQS validado contra AsyncAPI
        JsonNode reservedEvent = awaitPublishedEvents(resId, 1).get(0);
        assertEquals("VehicleReserved", reservedEvent.get("eventType").asText());
        assertEventMatchesContract(reservedEvent);

        // GET /reservations/{reservationId} -> 200
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/" + resId, tokenA));
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/" + resId, maintToken));

        // GET /reservations -> 200 (user & admin con filtros)
        assertResponseMatchesContract("GET", "/reservations", get("/reservations?status=ACTIVE&limit=10", tokenA));
        assertResponseMatchesContract(
                "GET",
                "/reservations",
                get("/reservations?userId=" + userA + "&vehicleId=" + veh1 + "&zoneId=tafira", adminJwt));

        // GET /reservations/vehicles/{vehicleId}/hold -> 200 (dueño, otro usuario, maintenance y vacío)
        HttpResponse<String> holdOwner = get("/reservations/vehicles/" + veh1 + "/hold", tokenA);
        assertEquals(200, holdOwner.statusCode());
        assertResponseMatchesContract("GET", "/reservations/vehicles/{vehicleId}/hold", holdOwner);

        HttpResponse<String> holdOther = get("/reservations/vehicles/" + veh1 + "/hold", tokenB);
        assertEquals(200, holdOther.statusCode());
        assertResponseMatchesContract("GET", "/reservations/vehicles/{vehicleId}/hold", holdOther);

        HttpResponse<String> holdEmpty = get("/reservations/vehicles/" + veh2 + "/hold", tokenB);
        assertEquals(200, holdEmpty.statusCode());
        assertResponseMatchesContract("GET", "/reservations/vehicles/{vehicleId}/hold", holdEmpty);

        // POST /reservations/{reservationId}/cancel -> 200 + replay + ReservationCancelled real en SQS
        String cancelKey = UUID.randomUUID().toString();
        HttpResponse<String> cancelled = post(
                "/reservations/" + resId + "/cancel",
                tokenA,
                cancelKey,
                Map.of("reason", "He cambiado de planes"));
        assertEquals(200, cancelled.statusCode(), cancelled.body());
        assertResponseMatchesContract("POST", "/reservations/{reservationId}/cancel", cancelled);

        HttpResponse<String> cancelReplay = post(
                "/reservations/" + resId + "/cancel",
                tokenA,
                cancelKey,
                Map.of("reason", "He cambiado de planes"));
        assertEquals(200, cancelReplay.statusCode(), cancelReplay.body());
        assertResponseMatchesContract("POST", "/reservations/{reservationId}/cancel", cancelReplay);

        List<JsonNode> eventsAfterCancel = awaitPublishedEvents(resId, 2);
        JsonNode cancelledEvent = eventsAfterCancel.stream()
                .filter(e -> "ReservationCancelled".equals(e.get("eventType").asText()))
                .findFirst()
                .orElseThrow();
        assertEventMatchesContract(cancelledEvent);

        // POST /reservations/expirations (con reloj mutable en instancia aislada para generar ReservationExpired real)
        String expTable = "urbanmove-reservations-ct-exp-" + UUID.randomUUID().toString().substring(0, 8);
        MutableClock clock = new MutableClock(Instant.parse("2026-11-15T12:00:00.000Z"));
        ServiceConfig expConfig = new ServiceConfig(
                "reservations-service",
                0,
                REGION,
                ENDPOINT,
                expTable,
                true,
                TOPIC_ARN,
                QUEUE_URL,
                1,
                AVAILABILITY.url().toString(),
                15,
                ServiceConfig.DEFAULT_LIST_HISTORY_DAYS,
                TEST_JWT_SECRET);
        try (RuntimeComponents expApp = ReservationsApplication.start(expConfig, clock)) {
            String vehExp = newVehicleId();
            AVAILABILITY.putVehicle(vehExp, "BIKE", "las-canteras", "AVAILABLE");
            HttpResponse<String> expCreated = requestOnPort(
                    expApp.port(),
                    "POST",
                    "/reservations",
                    "Bearer " + tokenA,
                    UUID.randomUUID().toString(),
                    null,
                    Map.of("vehicleId", vehExp));
            assertEquals(201, expCreated.statusCode(), expCreated.body());
            String expResId = json(expCreated).get("reservationId").asText();

            clock.advance(Duration.ofMinutes(15));
            HttpResponse<String> swept = requestOnPort(
                    expApp.port(),
                    "POST",
                    "/reservations/expirations",
                    "Bearer " + serviceExpirationToken(),
                    null,
                    null,
                    Map.of("maxBatchSize", 50));
            assertEquals(200, swept.statusCode(), swept.body());
            assertResponseMatchesContract("POST", "/reservations/expirations", swept);
            assertEquals(1, json(swept).get("expiredCount").asInt());

            // Barrido vacío también cumple el contrato
            HttpResponse<String> emptySweep = requestOnPort(
                    expApp.port(),
                    "POST",
                    "/reservations/expirations",
                    "Bearer " + serviceExpirationToken(),
                    null,
                    null,
                    null);
            assertEquals(200, emptySweep.statusCode(), emptySweep.body());
            assertResponseMatchesContract("POST", "/reservations/expirations", emptySweep);

            // Evento real ReservationExpired en SQS validado contra AsyncAPI
            List<JsonNode> expEvents = awaitPublishedEvents(expResId, 2);
            JsonNode expiredEvent = expEvents.stream()
                    .filter(e -> "ReservationExpired".equals(e.get("eventType").asText()))
                    .findFirst()
                    .orElseThrow();
            assertEventMatchesContract(expiredEvent);
        }
    }

    @Test
    void allErrorResponsesMatchOpenApiContract() {
        String userA = newUserId();
        String userB = newUserId();
        String veh1 = newVehicleId();
        String veh2 = newVehicleId();
        String vehBusy = newVehicleId();
        AVAILABILITY.putVehicle(veh1, "SCOOTER", "tafira", "AVAILABLE");
        AVAILABILITY.putVehicle(veh2, "BIKE", "tafira", "AVAILABLE");
        AVAILABILITY.putVehicle(vehBusy, "BIKE", "tafira", "LOW_BATTERY");

        String tokenA = userToken(userA);
        String tokenB = userToken(userB);
        String adminJwt = adminToken();

        // Crea una reserva activa de userA sobre veh1
        String keyA = UUID.randomUUID().toString();
        HttpResponse<String> resA = post("/reservations", tokenA, keyA, Map.of("vehicleId", veh1));
        assertEquals(201, resA.statusCode(), resA.body());
        String resId = json(resA).get("reservationId").asText();

        // POST /reservations: 400, 401, 403, 404, 409 (vehicle-not-available, active-reservation-exists, idempotency), 503
        assertResponseMatchesContract(
                "POST", "/reservations", post("/reservations", tokenA, null, Map.of("vehicleId", "bad", "extra", 1)));
        assertResponseMatchesContract(
                "POST", "/reservations", post("/reservations", null, UUID.randomUUID().toString(), Map.of("vehicleId", veh2)));
        assertResponseMatchesContract(
                "POST", "/reservations", post("/reservations", adminJwt, UUID.randomUUID().toString(), Map.of("vehicleId", veh2)));
        assertResponseMatchesContract(
                "POST", "/reservations", post("/reservations", tokenB, UUID.randomUUID().toString(), Map.of("vehicleId", "veh-missing-999")));

        HttpResponse<String> conflictVeh = post("/reservations", tokenB, UUID.randomUUID().toString(), Map.of("vehicleId", vehBusy));
        assertEquals(409, conflictVeh.statusCode());
        assertResponseMatchesContract("POST", "/reservations", conflictVeh);

        HttpResponse<String> conflictUser = post("/reservations", tokenA, UUID.randomUUID().toString(), Map.of("vehicleId", veh2));
        assertEquals(409, conflictUser.statusCode());
        assertResponseMatchesContract("POST", "/reservations", conflictUser);

        HttpResponse<String> conflictIdem = post("/reservations", tokenA, keyA, Map.of("vehicleId", veh2));
        assertEquals(409, conflictIdem.statusCode());
        assertResponseMatchesContract("POST", "/reservations", conflictIdem);

        AVAILABILITY.down(true);
        HttpResponse<String> dep503 = post("/reservations", tokenB, UUID.randomUUID().toString(), Map.of("vehicleId", veh2));
        assertEquals(503, dep503.statusCode());
        assertResponseMatchesContract("POST", "/reservations", dep503);
        AVAILABILITY.down(false);

        // GET /reservations: 400, 401, 403
        assertResponseMatchesContract("GET", "/reservations", get("/reservations?status=BOGUS&limit=999", adminJwt));
        assertResponseMatchesContract("GET", "/reservations", get("/reservations", null));
        assertResponseMatchesContract("GET", "/reservations", get("/reservations?userId=" + userA, tokenB));

        // GET /reservations/{reservationId}: 400, 401, 403, 404
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/BAD", tokenA));
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/" + resId, null));
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/" + resId, tokenB));
        assertResponseMatchesContract("GET", "/reservations/{reservationId}", get("/reservations/res-does-not-exist", adminJwt));

        // GET /reservations/vehicles/{vehicleId}/hold: 400, 401
        assertResponseMatchesContract("GET", "/reservations/vehicles/{vehicleId}/hold", get("/reservations/vehicles/BAD/hold", tokenA));
        assertResponseMatchesContract("GET", "/reservations/vehicles/{vehicleId}/hold", get("/reservations/vehicles/" + veh1 + "/hold", null));

        // POST /reservations/{reservationId}/cancel: 400 (SYSTEM_COMPENSATION:), 401, 403, 404, 409
        HttpResponse<String> badReason = post(
                "/reservations/" + resId + "/cancel",
                tokenA,
                UUID.randomUUID().toString(),
                Map.of("reason", "SYSTEM_COMPENSATION: spoofed"));
        assertEquals(400, badReason.statusCode());
        assertResponseMatchesContract("POST", "/reservations/{reservationId}/cancel", badReason);
        assertResponseMatchesContract(
                "POST", "/reservations/{reservationId}/cancel",
                post("/reservations/" + resId + "/cancel", null, UUID.randomUUID().toString(), null));
        assertResponseMatchesContract(
                "POST", "/reservations/{reservationId}/cancel",
                post("/reservations/" + resId + "/cancel", tokenB, UUID.randomUUID().toString(), null));
        assertResponseMatchesContract(
                "POST", "/reservations/{reservationId}/cancel",
                post("/reservations/res-does-not-exist/cancel", tokenA, UUID.randomUUID().toString(), null));

        // Cancelar y volver a cancelar con nueva clave -> 409 invalid-state-transition
        assertEquals(200, post("/reservations/" + resId + "/cancel", tokenA, UUID.randomUUID().toString(), null).statusCode());
        HttpResponse<String> invalidTransition =
                post("/reservations/" + resId + "/cancel", tokenA, UUID.randomUUID().toString(), null);
        assertEquals(409, invalidTransition.statusCode());
        assertResponseMatchesContract("POST", "/reservations/{reservationId}/cancel", invalidTransition);

        // POST /reservations/expirations: 400, 401, 403
        assertResponseMatchesContract(
                "POST", "/reservations/expirations",
                post("/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 0)));
        assertResponseMatchesContract(
                "POST", "/reservations/expirations",
                post("/reservations/expirations", null, null, null));
        HttpResponse<String> forbiddenSweep = post("/reservations/expirations", tokenA, null, null);
        assertEquals(403, forbiddenSweep.statusCode());
        assertResponseMatchesContract("POST", "/reservations/expirations", forbiddenSweep);
        assertTrue(true);
    }
}
