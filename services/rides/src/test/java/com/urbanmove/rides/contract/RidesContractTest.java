package com.urbanmove.rides.contract;

import static com.urbanmove.rides.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.rides.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.rides.integration.RidesApiTestSupport;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Valida respuestas HTTP contra `docs/contracts/openapi/rides.yaml` y eventos reales de SQS contra AsyncAPI. */
final class RidesContractTest extends RidesApiTestSupport {

    @Test
    void healthAndFullRideLifecycleMatchOpenApiAndAsyncApiContracts() throws Exception {
        HttpResponse<String> health = get("/health", null);
        assertEquals(200, health.statusCode());
        assertResponseMatchesContract("GET", "/health", health);

        DEPS.putVehicle("veh-0018", "BIKE", "las-canteras", "AVAILABLE");
        String userJwt = jwt("usr-0007", "user");

        // 201 Created (ActiveRide)
        HttpResponse<String> start = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0018\"}");
        assertEquals(201, start.statusCode());
        assertResponseMatchesContract("POST", "/rides", start);
        String rideId = JSON.readTree(start.body()).get("rideId").asText();
        assertEquals("/rides/" + rideId, start.headers().firstValue("Location").orElse(""));

        // RideStarted real en SQS
        JsonNode startedEvent = awaitEvent(rideId, "RideStarted");
        assertEventMatchesContract(startedEvent);

        // GET /rides/{rideId} ACTIVE
        HttpResponse<String> getActive = get("/rides/" + rideId, userJwt);
        assertEquals(200, getActive.statusCode());
        assertResponseMatchesContract("GET", "/rides/{rideId}", getActive);

        // 200 OK Finish (BIKE 740 s -> 1.80 EUR, sin distanceKm)
        CLOCK.advance(Duration.ofSeconds(740));
        HttpResponse<String> finish = post(
                "/rides/" + rideId + "/finish",
                userJwt,
                UUID.randomUUID().toString(),
                "{\"destinationZoneId\":\"tafira\"}");
        assertEquals(200, finish.statusCode());
        assertResponseMatchesContract("POST", "/rides/{rideId}/finish", finish);
        JsonNode finishedBody = JSON.readTree(finish.body());
        assertEquals(1.80, finishedBody.get("preliminaryCost").get("amount").asDouble(), 0.001);
        assertTrue(finishedBody.get("distanceKm").isNull());

        // RideFinished real en SQS
        JsonNode finishedEvent = awaitEvent(rideId, "RideFinished");
        assertEventMatchesContract(finishedEvent);

        // GET /rides/{rideId} FINISHED
        HttpResponse<String> getFinished = get("/rides/" + rideId, userJwt);
        assertEquals(200, getFinished.statusCode());
        assertResponseMatchesContract("GET", "/rides/{rideId}", getFinished);

        // 409 finish de un viaje ya FINISHED
        HttpResponse<String> doubleFinish = post(
                "/rides/" + rideId + "/finish",
                userJwt,
                UUID.randomUUID().toString(),
                "{\"destinationZoneId\":\"tafira\"}");
        assertEquals(409, doubleFinish.statusCode());
        assertResponseMatchesContract("POST", "/rides/{rideId}/finish", doubleFinish);
    }

    @Test
    void errorResponsesMatchProblemDetailsContract() throws Exception {
        String userJwt = jwt("usr-0007", "user");

        // 401 sin token
        HttpResponse<String> unauth = get("/rides", null);
        assertEquals(401, unauth.statusCode());
        assertResponseMatchesContract("GET", "/rides", unauth);

        // 400 validación
        HttpResponse<String> badReq = post("/rides", userJwt, "not-a-uuid", "{\"unknown\":1}");
        assertEquals(400, badReq.statusCode());
        assertResponseMatchesContract("POST", "/rides", badReq);

        // 404 vehículo inexistente
        HttpResponse<String> notFoundVeh = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-9999\"}");
        assertEquals(404, notFoundVeh.statusCode());
        assertResponseMatchesContract("POST", "/rides", notFoundVeh);

        // 503 dependencia caída
        DEPS.setAvailabilityDown(true);
        HttpResponse<String> depDown = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(503, depDown.statusCode());
        assertResponseMatchesContract("POST", "/rides", depDown);
    }
}
