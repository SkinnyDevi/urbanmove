package com.urbanmove.rides.integration;

import static com.urbanmove.rides.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.rides.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Pruebas de integración contra LocalStack real (DynamoDB + SNS + SQS): concurrencia, candados, idempotencia y outbox. */
final class RidesApiIntegrationTest extends RidesApiTestSupport {

    @Test
    void concurrentStartsOnSameVehicleAllowExactlyOne201() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String token = jwt("usr-conc-" + i, "user");
                Callable<HttpResponse<String>> task = () -> {
                    ready.countDown();
                    go.await();
                    return post(
                            "/rides",
                            token,
                            UUID.randomUUID().toString(),
                            "{\"vehicleId\":\"veh-0042\"}");
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            go.countDown();

            int created = 0;
            int conflicts = 0;
            for (Future<HttpResponse<String>> f : futures) {
                HttpResponse<String> resp = f.get();
                assertResponseMatchesContract("POST", "/rides", resp);
                if (resp.statusCode() == 201) {
                    created++;
                } else {
                    assertEquals(409, resp.statusCode());
                    conflicts++;
                }
            }
            assertEquals(1, created, "Exactly one concurrent startRide must succeed");
            assertEquals(threads - 1, conflicts);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void userCannotStartTwoActiveRides() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");
        DEPS.putVehicle("veh-0018", "BIKE", "tafira", "AVAILABLE");
        String userJwt = jwt("usr-0007", "user");

        HttpResponse<String> first = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(201, first.statusCode());
        String rideId = JSON.readTree(first.body()).get("rideId").asText();

        HttpResponse<String> second = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0018\"}");
        assertEquals(409, second.statusCode());
        assertResponseMatchesContract("POST", "/rides", second);
        JsonNode problem = JSON.readTree(second.body());
        assertEquals("/problems/active-ride-exists", problem.get("type").asText());
        assertEquals(rideId, problem.get("existingRideId").asText());
    }

    @Test
    void cannotUseAnotherUsersReservation() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "RESERVED");
        DEPS.putReservation("res-other-1", "usr-other", "veh-0042", "ACTIVE");

        HttpResponse<String> resp = post(
                "/rides",
                jwt("usr-0007", "user"),
                UUID.randomUUID().toString(),
                "{\"vehicleId\":\"veh-0042\",\"reservationId\":\"res-other-1\"}");
        assertEquals(403, resp.statusCode());
        assertResponseMatchesContract("POST", "/rides", resp);
    }

    @Test
    void idempotencyReplayDoesNotCallDependenciesEvenAfterRideFinishes() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");
        String userJwt = jwt("usr-0007", "user");
        String startKey = UUID.randomUUID().toString();

        HttpResponse<String> created = post("/rides", userJwt, startKey, "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(201, created.statusCode());
        String rideId = JSON.readTree(created.body()).get("rideId").asText();

        CLOCK.advance(Duration.ofSeconds(1350));
        HttpResponse<String> finished = post(
                "/rides/" + rideId + "/finish",
                userJwt,
                UUID.randomUUID().toString(),
                "{\"destinationZoneId\":\"mesa-y-lopez\",\"distanceKm\":6.4}");
        assertEquals(200, finished.statusCode());

        DEPS.resetCounters();
        DEPS.setReservationsDown(true);
        DEPS.setAvailabilityDown(true);

        HttpResponse<String> replay = post("/rides", userJwt, startKey, "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(200, replay.statusCode());
        assertResponseMatchesContract("POST", "/rides", replay);
        assertEquals("FINISHED", JSON.readTree(replay.body()).get("status").asText());
        assertEquals(0, DEPS.reservationsCalls.get(), "Idempotency replay must not call reservations");
        assertEquals(0, DEPS.availabilityCalls.get(), "Idempotency replay must not call availability");
    }

    @Test
    void serviceTokensReceive403OnEveryRideRouteEvenWithAdminRole() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");
        String startBody = "{\"vehicleId\":\"veh-0042\"}";
        HttpResponse<String> started = post(
                "/rides", jwt("usr-0007", "user"), UUID.randomUUID().toString(), startBody);
        assertEquals(201, started.statusCode());
        String rideId = JSON.readTree(started.body()).get("rideId").asText();
        String serviceJwt = jwt("svc-reservation-expiration", "admin", "user");

        HttpResponse<String> start = post("/rides", serviceJwt, UUID.randomUUID().toString(), startBody);
        assertEquals(403, start.statusCode());
        assertResponseMatchesContract("POST", "/rides", start);

        HttpResponse<String> list = get("/rides", serviceJwt);
        assertEquals(403, list.statusCode());
        assertResponseMatchesContract("GET", "/rides", list);

        HttpResponse<String> detail = get("/rides/" + rideId, serviceJwt);
        assertEquals(403, detail.statusCode());
        assertResponseMatchesContract("GET", "/rides/{rideId}", detail);

        HttpResponse<String> finish = post(
                "/rides/" + rideId + "/finish",
                serviceJwt,
                UUID.randomUUID().toString(),
                "{\"destinationZoneId\":\"mesa-y-lopez\"}");
        assertEquals(403, finish.statusCode());
        assertResponseMatchesContract("POST", "/rides/{rideId}/finish", finish);
    }

    @Test
    void adminCanFinishAbandonedRideAndReleaseLocks() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");
        String userJwt = jwt("usr-0007", "user");
        String adminJwt = jwt("usr-admin", "admin");

        HttpResponse<String> started = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(201, started.statusCode());
        String rideId = JSON.readTree(started.body()).get("rideId").asText();

        CLOCK.advance(Duration.ofSeconds(1350));
        HttpResponse<String> closedByAdmin = post(
                "/rides/" + rideId + "/finish",
                adminJwt,
                UUID.randomUUID().toString(),
                "{\"destinationZoneId\":\"mesa-y-lopez\",\"distanceKm\":6.4}");
        assertEquals(200, closedByAdmin.statusCode());
        assertResponseMatchesContract("POST", "/rides/{rideId}/finish", closedByAdmin);
        JsonNode closedBody = JSON.readTree(closedByAdmin.body());
        assertEquals(4.91, closedBody.get("preliminaryCost").get("amount").asDouble(), 0.001);
        assertEquals("EUR", closedBody.get("preliminaryCost").get("currency").asText());

        // Real RideFinished event in SQS matches AsyncAPI
        JsonNode rideFinishedEvent = awaitEvent(rideId, "RideFinished");
        assertEventMatchesContract(rideFinishedEvent);

        // User and vehicle locks are released -> user can start again on same vehicle
        HttpResponse<String> restarted = post(
                "/rides", userJwt, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(201, restarted.statusCode());
    }

    @Test
    void autoLinksOwnReservationWhenReservationIdOmitted() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "RESERVED");
        DEPS.putHold("veh-0042", true, true, "res-auto-1");

        HttpResponse<String> resp = post(
                "/rides",
                jwt("usr-0007", "user"),
                UUID.randomUUID().toString(),
                "{\"vehicleId\":\"veh-0042\"}");
        assertEquals(201, resp.statusCode());
        assertResponseMatchesContract("POST", "/rides", resp);
        JsonNode body = JSON.readTree(resp.body());
        assertEquals("res-auto-1", body.get("reservationId").asText());

        JsonNode event = awaitEvent(body.get("rideId").asText(), "RideStarted");
        assertEventMatchesContract(event);
        assertEquals("res-auto-1", event.get("payload").get("reservationId").asText());
    }

    @Test
    void outboxRecoveryPublishesPendingEventAndDeletesOutboxItem() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        DomainEvent.RideStarted pendingEvent = new DomainEvent.RideStarted(
                new RideDetails(
                    new RideId("ride-outbox-1"),
                    new VehicleId("veh-0099"),
                    VehicleType.BIKE,
                    new UserId("usr-0007"),
                    Optional.of(new ReservationId("res-0099")),
                    new ZoneId("tafira"),
                    BASE_TIME),
                BASE_TIME);
        EventEnvelopes.SerializedEvent serialized = new EventEnvelopes(JSON)
                .serialize(new EventDispatcher.OutgoingEvent(eventId, correlationId, pendingEvent));

        String outboxPk = RidesTable.outboxKey(serialized.eventId());
        DYNAMO.putItem(r -> r.tableName(TABLE).item(Map.of(
                RidesTable.PK, AttributeValue.fromS(outboxPk),
                "entityType", AttributeValue.fromS("OUTBOX"),
                "eventId", AttributeValue.fromS(serialized.eventId()),
                "eventType", AttributeValue.fromS(serialized.eventType()),
                "correlationId", AttributeValue.fromS(serialized.correlationId()),
                "envelope", AttributeValue.fromS(serialized.envelopeJson()),
                RidesTable.GSI1_PK, AttributeValue.fromS(RidesTable.OUTBOX_PARTITION),
                RidesTable.GSI1_SK, AttributeValue.fromS(serialized.createdAt() + "#" + serialized.eventId()))));

        int relayed = APP.outboxPublisher().relayPending();
        assertEquals(1, relayed);

        JsonNode sqsEvent = awaitEvent("ride-outbox-1", "RideStarted");
        assertEventMatchesContract(sqsEvent);
        assertEquals(correlationId.toString(), sqsEvent.get("correlationId").asText());

        var after = DYNAMO.getItem(r -> r.tableName(TABLE)
                .consistentRead(true)
                .key(Map.of(RidesTable.PK, AttributeValue.fromS(outboxPk))));
        assertFalse(after.hasItem() && !after.item().isEmpty(), "Outbox item must be deleted after SNS publish");
    }

    @Test
    void listRidesExercisesGsi2Gsi1ActiveAndAdminScanWithPagination() throws Exception {
        DEPS.putVehicle("veh-0042", "SCOOTER", "tafira", "AVAILABLE");
        DEPS.putVehicle("veh-0018", "BIKE", "las-canteras", "AVAILABLE");
        String user1 = jwt("usr-0001", "user");
        String user2 = jwt("usr-0002", "user");
        String maint = jwt("usr-maint", "maintenance");

        // Ride 1 (user1, finished)
        HttpResponse<String> r1 = post("/rides", user1, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");
        String r1Id = JSON.readTree(r1.body()).get("rideId").asText();
        CLOCK.advance(Duration.ofSeconds(740));
        post("/rides/" + r1Id + "/finish", user1, UUID.randomUUID().toString(), "{\"destinationZoneId\":\"mesa-y-lopez\"}");

        // Ride 2 (user1, active)
        CLOCK.advance(Duration.ofSeconds(60));
        post("/rides", user1, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0042\"}");

        // Ride 3 (user2, active)
        CLOCK.advance(Duration.ofSeconds(60));
        post("/rides", user2, UUID.randomUUID().toString(), "{\"vehicleId\":\"veh-0018\"}");

        // GSI2 + pagination (user1, limit=1)
        HttpResponse<String> page1 = get("/rides?limit=1", user1);
        assertEquals(200, page1.statusCode());
        assertResponseMatchesContract("GET", "/rides", page1);
        JsonNode p1 = JSON.readTree(page1.body());
        assertEquals(1, p1.get("items").size());
        assertNotNull(p1.get("nextCursor").asText(null));

        HttpResponse<String> page2 = get("/rides?limit=1&cursor=" + p1.get("nextCursor").asText(), user1);
        assertEquals(200, page2.statusCode());
        JsonNode p2 = JSON.readTree(page2.body());
        assertEquals(1, p2.get("items").size());
        assertTrue(p2.get("nextCursor").isNull());

        // GSI1 global active (maintenance, status=ACTIVE without userId)
        HttpResponse<String> activeGlobal = get("/rides?status=ACTIVE", maint);
        assertEquals(200, activeGlobal.statusCode());
        assertEquals(2, JSON.readTree(activeGlobal.body()).get("items").size());

        // Global Scan with destinationZoneId (only finished ride matches)
        HttpResponse<String> finishedInMesa = get("/rides?destinationZoneId=mesa-y-lopez", maint);
        assertEquals(200, finishedInMesa.statusCode());
        assertEquals(1, JSON.readTree(finishedInMesa.body()).get("items").size());
        assertEquals(r1Id, JSON.readTree(finishedInMesa.body()).get("items").get(0).get("rideId").asText());
    }
}
