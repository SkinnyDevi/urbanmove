package com.urbanmove.reservations.integration;

import static com.urbanmove.reservations.contract.Contracts.assertEventMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.access.RoleSet;
import com.urbanmove.reservations.architecture.model.access.ServiceId;
import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.expiration.ExpireReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.expiration.SweepBudget;
import com.urbanmove.reservations.architecture.usecases.reservation.create.CreateReservationUseCase;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.config.ReservationsApplication;
import com.urbanmove.reservations.infrastructure.config.RuntimeComponents;
import com.urbanmove.reservations.infrastructure.config.ServiceConfig;
import com.urbanmove.reservations.infrastructure.health.HealthCheckHandler;
import com.urbanmove.reservations.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.reservations.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.http.ReservationRoutes;
import com.urbanmove.reservations.infrastructure.in.http.ReservationsHttpApi;
import com.urbanmove.reservations.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CancelReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CreateReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ExpireReservationsHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetVehicleHoldHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ListReservationsHandler;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import com.urbanmove.reservations.infrastructure.out.availability.HttpAvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationCandidates;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.reservations.unit.MutableClock;
import io.javalin.Javalin;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** Tests de integración completos contra LocalStack 4.14.0 (DynamoDB, SNS, SQS + DLQ) y FakeAvailability. */
final class ReservationsApiIntegrationTest extends ReservationsApiTestSupport {

    private static final Instant BASE_TIME = Instant.parse("2026-11-15T14:00:00.000Z");

    @Nested
    class LifecycleIdempotencyAndPrivacy {

        @Test
        void replayReturns200EvenAfterConvertedAndVehicleInUseAndReusedKeyReturns409() {
            String user = newUserId();
            String otherUser = newUserId();
            String veh = newVehicleId();
            String vehOther = newVehicleId();
            AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");
            AVAILABILITY.putVehicle(vehOther, "BIKE", "tafira", "AVAILABLE");

            String token = userToken(user);
            String idemKey = UUID.randomUUID().toString();
            UUID corrId = UUID.randomUUID();
            HttpResponse<String> created = request(
                    "POST", "/reservations", token, idemKey, corrId.toString(), Map.of("vehicleId", veh));
            assertEquals(201, created.statusCode(), created.body());
            String resId = json(created).get("reservationId").asText();

            // Llega RideStarted -> reserva pasa a CONVERTED y vehículo pasa a IN_USE en availability
            AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "IN_USE");
            publishToBus(
                    "RideStarted",
                    rideStartedJson(
                            UUID.randomUUID(),
                            newRideId(),
                            veh,
                            "SCOOTER",
                            user,
                            resId,
                            "tafira",
                            Instant.now(),
                            UUID.randomUUID()));

            awaitCondition("reservation converted", () -> {
                HttpResponse<String> got = get("/reservations/" + resId, token);
                return got.statusCode() == 200 && "CONVERTED".equals(json(got).get("status").asText());
            });

            // Repetición idempotente tras CONVERTED e IN_USE devuelve 200 OK con la reserva CONVERTED
            HttpResponse<String> replay = post("/reservations", token, idemKey, Map.of("vehicleId", veh));
            assertEquals(200, replay.statusCode(), replay.body());
            assertEquals("CONVERTED", json(replay).get("status").asText());

            // Clave reutilizada con otro vehículo o por otro usuario -> 409 idempotency-key-reused
            HttpResponse<String> reusedVehicle = post("/reservations", token, idemKey, Map.of("vehicleId", vehOther));
            assertEquals(409, reusedVehicle.statusCode());
            assertEquals("/problems/idempotency-key-reused", json(reusedVehicle).get("type").asText());

            HttpResponse<String> reusedOtherUser =
                    post("/reservations", userToken(otherUser), idemKey, Map.of("vehicleId", veh));
            assertEquals(409, reusedOtherUser.statusCode());
            assertEquals("/problems/idempotency-key-reused", json(reusedOtherUser).get("type").asText());
        }

        @Test
        void getVehicleHoldNeverExposesOtherUsersReservationIdToUserRole() {
            String owner = newUserId();
            String other = newUserId();
            String veh = newVehicleId();
            AVAILABILITY.putVehicle(veh, "BIKE", "triana", "AVAILABLE");

            HttpResponse<String> created =
                    post("/reservations", userToken(owner), UUID.randomUUID().toString(), Map.of("vehicleId", veh));
            assertEquals(201, created.statusCode(), created.body());
            String resId = json(created).get("reservationId").asText();

            JsonNode ownerHold = json(get("/reservations/vehicles/" + veh + "/hold", userToken(owner)));
            assertTrue(ownerHold.get("held").asBoolean());
            assertTrue(ownerHold.get("heldByRequester").asBoolean());
            assertEquals(resId, ownerHold.get("reservationId").asText());

            JsonNode otherHold = json(get("/reservations/vehicles/" + veh + "/hold", userToken(other)));
            assertTrue(otherHold.get("held").asBoolean());
            assertFalse(otherHold.get("heldByRequester").asBoolean());
            assertTrue(otherHold.get("reservationId").isNull());

            JsonNode maintHold = json(get("/reservations/vehicles/" + veh + "/hold", maintenanceToken()));
            assertTrue(maintHold.get("held").asBoolean());
            assertFalse(maintHold.get("heldByRequester").asBoolean());
            assertEquals(resId, maintHold.get("reservationId").asText());

            JsonNode adminHold = json(get("/reservations/vehicles/" + veh + "/hold", adminToken()));
            assertEquals(resId, adminHold.get("reservationId").asText());
        }

        @Test
        void serviceTokenIsRestrictedToExpirationsWhileHumanAdminCanAccessAllRoutes() {
            String user = newUserId();
            String veh = newVehicleId();
            AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");

            HttpResponse<String> created =
                    post("/reservations", userToken(user), UUID.randomUUID().toString(), Map.of("vehicleId", veh));
            assertEquals(201, created.statusCode());
            String resId = json(created).get("reservationId").asText();

            String svcJwt = serviceExpirationToken();
            String humanAdminJwt = adminToken();

            // Token de servicio (svc-reservation-expiration, roles=[admin]): 403 en consultas y 200 en expirations
            assertEquals(403, get("/reservations/" + resId, svcJwt).statusCode());
            assertEquals(403, get("/reservations", svcJwt).statusCode());
            assertEquals(403, get("/reservations/vehicles/" + veh + "/hold", svcJwt).statusCode());
            assertEquals(200, post("/reservations/expirations", svcJwt, null, Map.of("maxBatchSize", 10)).statusCode());

            // Admin humano: 200 en todas las rutas
            assertEquals(200, get("/reservations/" + resId, humanAdminJwt).statusCode());
            assertEquals(200, get("/reservations", humanAdminJwt).statusCode());
            assertEquals(200, get("/reservations/vehicles/" + veh + "/hold", humanAdminJwt).statusCode());
            assertEquals(200, post("/reservations/expirations", humanAdminJwt, null, Map.of("maxBatchSize", 10)).statusCode());
        }
    }

    @Nested
    class ConcurrencyAndAntiDoubleBooking {

        @Test
        void nUsersReservingSameVehicleConcurrentlyYieldsExactlyOne201AndNMinusOne409() throws Exception {
            int n = 10;
            String veh = newVehicleId();
            AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");

            ExecutorService pool = Executors.newFixedThreadPool(n);
            CountDownLatch ready = new CountDownLatch(n);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();

            for (int i = 0; i < n; i++) {
                String uid = newUserId();
                String jwt = userToken(uid);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return post("/reservations", jwt, UUID.randomUUID().toString(), Map.of("vehicleId", veh));
                }));
            }
            ready.await();
            go.countDown();

            int created = 0;
            int conflicts = 0;
            for (Future<HttpResponse<String>> f : futures) {
                HttpResponse<String> resp = f.get();
                if (resp.statusCode() == 201) {
                    created++;
                } else if (resp.statusCode() == 409) {
                    conflicts++;
                } else {
                    throw new AssertionError("Unexpected status " + resp.statusCode() + ": " + resp.body());
                }
            }
            pool.shutdownNow();

            assertEquals(1, created, "Exactly one user must win the vehicle hold");
            assertEquals(n - 1, conflicts, "All other N-1 users must get 409");
        }

        @Test
        void sameUserAttemptingTwoReservationsConcurrentlyYieldsExactlyOne201AndOne409WithExistingId()
                throws Exception {
            String user = newUserId();
            String token = userToken(user);
            String veh1 = newVehicleId();
            String veh2 = newVehicleId();
            AVAILABILITY.putVehicle(veh1, "BIKE", "tafira", "AVAILABLE");
            AVAILABILITY.putVehicle(veh2, "SCOOTER", "triana", "AVAILABLE");

            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);

            Future<HttpResponse<String>> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return post("/reservations", token, UUID.randomUUID().toString(), Map.of("vehicleId", veh1));
            });
            Future<HttpResponse<String>> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return post("/reservations", token, UUID.randomUUID().toString(), Map.of("vehicleId", veh2));
            });
            ready.await();
            go.countDown();

            List<HttpResponse<String>> responses = List.of(f1.get(), f2.get());
            pool.shutdownNow();

            HttpResponse<String> win = responses.stream().filter(r -> r.statusCode() == 201).findFirst().orElseThrow();
            HttpResponse<String> lose = responses.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();
            String winningId = json(win).get("reservationId").asText();
            JsonNode loseJson = json(lose);
            assertEquals("/problems/active-reservation-exists", loseJson.get("type").asText());
            assertEquals(winningId, loseJson.get("existingReservationId").asText());
        }

        @Test
        void concurrentCancelAndSweepCommitExactlyOneTransition() throws Exception {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String user = newUserId();
                String token = userToken(user);
                String veh = newVehicleId();
                AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");

                HttpResponse<String> created = inst.post("/reservations", token, UUID.randomUUID().toString(), Map.of("vehicleId", veh));
                assertEquals(201, created.statusCode(), created.body());
                String resId = json(created).get("reservationId").asText();

                // Avanza justo al límite donde ambos compiten (sweep puede verla vencida, cancel justo en la carrera)
                inst.clock.advance(Duration.ofMinutes(15));

                ExecutorService pool = Executors.newFixedThreadPool(2);
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);

                Future<HttpResponse<String>> cancelFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return inst.post("/reservations/" + resId + "/cancel", token, UUID.randomUUID().toString(), null);
                });
                Future<HttpResponse<String>> sweepFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return inst.post("/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 50));
                });
                ready.await();
                go.countDown();

                HttpResponse<String> cancelResp = cancelFuture.get();
                HttpResponse<String> sweepResp = sweepFuture.get();
                pool.shutdownNow();

                assertEquals(200, sweepResp.statusCode());
                // Como clock == expiresAt, cancel devuelve 409 EXPIRED (expirando en línea o viendo el barrido)
                assertEquals(409, cancelResp.statusCode(), cancelResp.body());
                assertEquals("EXPIRED", json(inst.get("/reservations/" + resId, token)).get("status").asText());
                // Exactamente 1 ReservationExpired publicado (nunca 2!)
                List<JsonNode> events = awaitPublishedEvents(resId, 2);
                long expiredEvents = events.stream()
                        .filter(e -> "ReservationExpired".equals(e.get("eventType").asText()))
                        .count();
                assertEquals(1L, expiredEvents);
            }
        }
    }

    @Nested
    class LazyExpirationSweepAndDynamoInvariants {

        @Test
        void lazyReadsDoNotMutateDynamoItemsNeverHaveExpiresAtAndCommandsExpireInlineWithOriginCorrelation() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String userA = newUserId();
                String userB = newUserId();
                String veh1 = newVehicleId();
                String veh2 = newVehicleId();
                AVAILABILITY.putVehicle(veh1, "SCOOTER", "tafira", "AVAILABLE");
                AVAILABILITY.putVehicle(veh2, "BIKE", "triana", "AVAILABLE");

                UUID originCorr1 = UUID.randomUUID();
                HttpResponse<String> r1 = inst.request(
                        "POST", "/reservations", userToken(userA), UUID.randomUUID().toString(),
                        originCorr1.toString(), Map.of("vehicleId", veh1));
                assertEquals(201, r1.statusCode(), r1.body());
                String res1 = json(r1).get("reservationId").asText();

                // Verificar en DynamoDB que RESERVATION#, VEHICLE#HOLD y USER#HOLD NUNCA tienen atributo expiresAt
                Map<String, AttributeValue> resItem = readDynamoItem(inst.table, ReservationsTable.reservationKey(res1));
                Map<String, AttributeValue> vehHold = readDynamoItem(inst.table, ReservationsTable.vehicleHoldKey(veh1));
                Map<String, AttributeValue> usrHold = readDynamoItem(inst.table, ReservationsTable.userHoldKey(userA));
                assertFalse(resItem.containsKey("expiresAt"), "RESERVATION# must never have expiresAt");
                assertFalse(vehHold.containsKey("expiresAt"), "VEHICLE#HOLD must never have expiresAt");
                assertFalse(usrHold.containsKey("expiresAt"), "USER#HOLD must never have expiresAt");
                assertNotNull(resItem.get("holdExpiresAt"));
                assertNotNull(resItem.get("gsi1pk"));

                // Avanza exactamente 15 min (expiresAt == now)
                inst.clock.advance(Duration.ofMinutes(15));

                // GET proyecta EXPIRED y getVehicleHold proyecta held=false SIN mutar DynamoDB
                JsonNode projected = json(inst.get("/reservations/" + res1, userToken(userA)));
                assertEquals("EXPIRED", projected.get("status").asText());
                assertEquals(projected.get("expiresAt").asText(), projected.get("expiredAt").asText());
                JsonNode holdView = json(inst.get("/reservations/vehicles/" + veh1 + "/hold", userToken(userA)));
                assertFalse(holdView.get("held").asBoolean());

                Map<String, AttributeValue> stillActiveInDb =
                        readDynamoItem(inst.table, ReservationsTable.reservationKey(res1));
                assertEquals("ACTIVE", stillActiveInDb.get("status").s());

                // createReservation por userB sobre veh1 expira res1 en línea con originCorr1 y crea la nueva reserva
                HttpResponse<String> r2 = inst.post(
                        "/reservations", userToken(userB), UUID.randomUUID().toString(), Map.of("vehicleId", veh1));
                assertEquals(201, r2.statusCode(), r2.body());
                String res2 = json(r2).get("reservationId").asText();

                List<JsonNode> res1Events = awaitPublishedEvents(res1, 2);
                JsonNode expEvt1 = res1Events.stream()
                        .filter(e -> "ReservationExpired".equals(e.get("eventType").asText()))
                        .findFirst()
                        .orElseThrow();
                assertEquals(originCorr1.toString(), expEvt1.get("correlationId").asText());
                assertEventMatchesContract(expEvt1);

                // Al cerrar res1 desaparecen gsi1pk/gsi1sk
                Map<String, AttributeValue> closedInDb =
                        readDynamoItem(inst.table, ReservationsTable.reservationKey(res1));
                assertEquals("EXPIRED", closedInDb.get("status").s());
                assertFalse(closedInDb.containsKey("gsi1pk"));
                assertFalse(closedInDb.containsKey("gsi1sk"));

                // cancelReservation sobre reserva ya vencida expira en línea y devuelve 409 EXPIRED
                UUID originCorr2 = UUID.randomUUID();
                HttpResponse<String> r3 = inst.request(
                        "POST", "/reservations", userToken(userA), UUID.randomUUID().toString(),
                        originCorr2.toString(), Map.of("vehicleId", veh2));
                assertEquals(201, r3.statusCode(), r3.body());
                String res3 = json(r3).get("reservationId").asText();

                inst.clock.advance(Duration.ofMinutes(15));
                HttpResponse<String> cancelExpired = inst.post(
                        "/reservations/" + res3 + "/cancel", userToken(userA), UUID.randomUUID().toString(), null);
                assertEquals(409, cancelExpired.statusCode(), cancelExpired.body());
                assertEquals("/problems/invalid-state-transition", json(cancelExpired).get("type").asText());
                assertEquals("EXPIRED", json(cancelExpired).get("currentState").asText());

                // El hold de res2 (vencido también ahora) queda listo para el barrido
                assertEquals(
                        res2,
                        readDynamoItem(inst.table, ReservationsTable.vehicleHoldKey(veh1)).get("reservationId").s());
            }
        }

        @Test
        void sweepPaginatesWithMaxBatchSizeHasMoreAndIncludesExactExpiresAt() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                for (int i = 1; i <= 3; i++) {
                    String u = newUserId();
                    String v = newVehicleId();
                    AVAILABILITY.putVehicle(v, "BIKE", "tafira", "AVAILABLE");
                    assertEquals(201, inst.post("/reservations", userToken(u), UUID.randomUUID().toString(), Map.of("vehicleId", v)).statusCode());
                    inst.clock.advance(Duration.ofSeconds(1));
                }
                // Avanza justo hasta el vencimiento exacto de la 3a reserva
                inst.clock.set(BASE_TIME.plus(Duration.ofMinutes(15)).plusSeconds(2));

                HttpResponse<String> b1 = inst.post(
                        "/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 2));
                assertEquals(200, b1.statusCode(), b1.body());
                assertEquals(2, json(b1).get("expiredCount").asInt());
                assertTrue(json(b1).get("hasMore").asBoolean());

                HttpResponse<String> b2 = inst.post(
                        "/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 2));
                assertEquals(200, b2.statusCode(), b2.body());
                assertEquals(1, json(b2).get("expiredCount").asInt());
                assertFalse(json(b2).get("hasMore").asBoolean());
            }
        }

        @Test
        void sweepConditionalDeleteNeverDeletesSubsequentHoldAndListPaginatesWithLazyProjection() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String user = newUserId();
                String token = userToken(user);
                String v1 = newVehicleId();
                String v2 = newVehicleId();
                AVAILABILITY.putVehicle(v1, "BIKE", "tafira", "AVAILABLE");
                AVAILABILITY.putVehicle(v2, "SCOOTER", "triana", "AVAILABLE");

                // 1. Crea 2 reservas secuenciales del mismo usuario (1a cancelada, 2a activa vencida) para probar listado + cursor
                String r1 = json(inst.post("/reservations", token, UUID.randomUUID().toString(), Map.of("vehicleId", v1)))
                        .get("reservationId").asText();
                assertEquals(200, inst.post("/reservations/" + r1 + "/cancel", token, UUID.randomUUID().toString(), null).statusCode());

                inst.clock.advance(Duration.ofSeconds(10));
                String r2 = json(inst.post("/reservations", token, UUID.randomUUID().toString(), Map.of("vehicleId", v2)))
                        .get("reservationId").asText();

                // Avanza 15 min -> r2 vencida perezosamente; GET /reservations?status=ACTIVE la omite, ?status=EXPIRED la incluye
                inst.clock.advance(Duration.ofMinutes(15));
                assertEquals(0, json(inst.get("/reservations?status=ACTIVE", token)).get("items").size());
                assertEquals(1, json(inst.get("/reservations?status=EXPIRED", token)).get("items").size());

                // Paginación descendente por cursor sobre gsi2 (limit=1 -> r2 primero, luego r1)
                JsonNode page1 = json(inst.get("/reservations?limit=1", token));
                assertEquals(1, page1.get("items").size());
                assertEquals(r2, page1.get("items").get(0).get("reservationId").asText());
                String nextCursor = page1.get("nextCursor").asText();
                assertFalse(nextCursor.isBlank());

                JsonNode page2 = json(inst.get("/reservations?limit=1&cursor=" + nextCursor, token));
                assertEquals(1, page2.get("items").size());
                assertEquals(r1, page2.get("items").get(0).get("reservationId").asText());
                assertTrue(page2.get("nextCursor").isNull());

                // 2. Corrompe deliberadamente VEHICLE#v2#HOLD para que apunte a una reserva posterior res-newer:
                // el barrido debe detectar BrokenHoldInvariant y NO borrar el hold posterior de res-newer.
                DYNAMO.putItem(r -> r.tableName(inst.table).item(Map.of(
                        ReservationsTable.PK, AttributeValue.fromS(ReservationsTable.vehicleHoldKey(v2)),
                        "reservationId", AttributeValue.fromS("res-newer-999"),
                        "userId", AttributeValue.fromS("usr-other-999"),
                        ReservationsTable.HOLD_EXPIRES_AT,
                        AttributeValue.fromS(ReservationsTable.timestamp(inst.clock.instant().plus(Duration.ofMinutes(15)))))));

                HttpResponse<String> sweep = inst.post(
                        "/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 50));
                assertEquals(200, sweep.statusCode(), sweep.body());
                assertEquals(0, json(sweep).get("expiredCount").asInt());
                assertEquals(
                        "res-newer-999",
                        readDynamoItem(inst.table, ReservationsTable.vehicleHoldKey(v2)).get("reservationId").s());

                // El candidato con BrokenHoldInvariant pasa a cuarentena (gsi1pk = BROKEN_HOLDS) siguiendo ACTIVE
                Map<String, AttributeValue> quarantined = readDynamoItem(inst.table, ReservationsTable.reservationKey(r2));
                assertEquals("ACTIVE", quarantined.get("status").s());
                assertEquals(ReservationsTable.BROKEN_HOLDS_PARTITION, quarantined.get(ReservationsTable.GSI1_PK).s());

                // Un segundo barrido ya no se atasca en r2 y devuelve hasMore = false
                HttpResponse<String> secondSweep = inst.post(
                        "/reservations/expirations", serviceExpirationToken(), null, Map.of("maxBatchSize", 50));
                assertEquals(200, secondSweep.statusCode(), secondSweep.body());
                assertEquals(0, json(secondSweep).get("expiredCount").asInt());
                assertFalse(json(secondSweep).get("hasMore").asBoolean());
            }
        }
    }

    @Nested
    class Races5A5B6AndSqsResilience {

        @Test
        void race5ACompensatesOtherUserHoldAndOwnOtherVehicleHoldEvenWhenReferencedResWasExpired() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String userA = newUserId();
                String userB = newUserId();
                String v1 = newVehicleId();
                String v2 = newVehicleId();
                AVAILABILITY.putVehicle(v1, "BIKE", "tafira", "AVAILABLE");
                AVAILABILITY.putVehicle(v2, "SCOOTER", "tafira", "AVAILABLE");

                // B crea reserva en v2 y la cancela (quedará cerrada para probar R5 sin inhibir R3b/R4)
                HttpResponse<String> oldBResp = inst.post("/reservations", userToken(userB), UUID.randomUUID().toString(), Map.of("vehicleId", v2));
                String oldBId = json(oldBResp).get("reservationId").asText();
                assertEquals(200, inst.post("/reservations/" + oldBId + "/cancel", userToken(userB), UUID.randomUUID().toString(), null).statusCode());

                // A reserva v2 y B reserva v1
                String resAId = json(inst.post("/reservations", userToken(userA), UUID.randomUUID().toString(), Map.of("vehicleId", v2))).get("reservationId").asText();
                String resBId = json(inst.post("/reservations", userToken(userB), UUID.randomUUID().toString(), Map.of("vehicleId", v1))).get("reservationId").asText();

                // B inicia viaje en v2 referenciando la vieja oldBId -> debe disparar R2 + R3b(resA) + R4(resB) + R5(oldB)
                String rideId = newRideId();
                UUID rideCorr = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(
                                UUID.randomUUID(), rideId, v2, "SCOOTER", userB, oldBId, "tafira", inst.clock.instant(), rideCorr));

                awaitCondition("both holds compensated", () -> {
                    String stA = json(inst.get("/reservations/" + resAId, userToken(userA))).get("status").asText();
                    String stB = json(inst.get("/reservations/" + resBId, userToken(userB))).get("status").asText();
                    return "CANCELLED".equals(stA) && "CANCELLED".equals(stB);
                });

                JsonNode gotA = json(inst.get("/reservations/" + resAId, userToken(userA)));
                assertTrue(gotA.get("cancellationReason").asText().startsWith("SYSTEM_COMPENSATION:"));
                JsonNode gotB = json(inst.get("/reservations/" + resBId, userToken(userB)));
                assertTrue(gotB.get("cancellationReason").asText().startsWith("SYSTEM_COMPENSATION:"));

                // Verifica eventos ReservationCancelled reales en SQS con correlationId del RideStarted y AsyncAPI válidos
                List<JsonNode> evA = awaitPublishedEvents(resAId, 2);
                JsonNode cancelA = evA.stream().filter(e -> "ReservationCancelled".equals(e.get("eventType").asText())).findFirst().orElseThrow();
                assertEquals(rideCorr.toString(), cancelA.get("correlationId").asText());
                assertEventMatchesContract(cancelA);
            }
        }

        @Test
        void race5AExpiredBranchEmitsReservationExpiredWhenHoldExpiredBeforeStartedAt() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String userA = newUserId();
                String userB = newUserId();
                String v2 = newVehicleId();
                AVAILABILITY.putVehicle(v2, "SCOOTER", "tafira", "AVAILABLE");

                UUID origCorrA = UUID.randomUUID();
                String resAId = json(inst.request(
                        "POST", "/reservations", userToken(userA), UUID.randomUUID().toString(),
                        origCorrA.toString(), Map.of("vehicleId", v2))).get("reservationId").asText();

                // Avanza 15 min -> resA tiene holdExpiresAt <= startedAt
                inst.clock.advance(Duration.ofMinutes(15));
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(
                                UUID.randomUUID(), newRideId(), v2, "SCOOTER", userB, null, "tafira", inst.clock.instant(), UUID.randomUUID()));

                awaitCondition("resA expired in DB", () -> {
                    Map<String, AttributeValue> item = readDynamoItem(inst.table, ReservationsTable.reservationKey(resAId));
                    return "EXPIRED".equals(item.get("status").s());
                });

                List<JsonNode> evA = awaitPublishedEvents(resAId, 2);
                JsonNode expA = evA.stream().filter(e -> "ReservationExpired".equals(e.get("eventType").asText())).findFirst().orElseThrow();
                assertEquals(origCorrA.toString(), expA.get("correlationId").asText());
                assertEventMatchesContract(expA);
            }
        }

        @Test
        void race5BActiveRideMarkerBlocksCreateEvenWhenAvailabilitySaysAvailableAndExpiresAfter24h() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String userA = newUserId();
                String userB = newUserId();
                String veh = newVehicleId();
                // availability retrasada sigue diciendo AVAILABLE
                AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");

                String newerRide = newRideId();
                String olderRide = newRideId();
                Instant startedNewer = inst.clock.instant();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(
                                UUID.randomUUID(), newerRide, veh, "SCOOTER", userB, null, "tafira", startedNewer, UUID.randomUUID()));

                awaitCondition("active ride marker written", () -> {
                    Map<String, AttributeValue> m = readDynamoItem(inst.table, ReservationsTable.vehicleRideKey(veh));
                    return m != null && !m.isEmpty() && newerRide.equals(m.get("rideId").s());
                });

                // Un RideStarted más antiguo NO pisa el marcador más reciente
                UUID olderEventId = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(
                                olderEventId, olderRide, veh, "SCOOTER", userA, null, "tafira", startedNewer.minusSeconds(60), UUID.randomUUID()));
                awaitCondition("older event processed", () -> {
                    Map<String, AttributeValue> p = readDynamoItem(inst.table, ReservationsTable.processedKey(olderEventId.toString()));
                    return p != null && !p.isEmpty();
                });
                assertEquals(newerRide, readDynamoItem(inst.table, ReservationsTable.vehicleRideKey(veh)).get("rideId").s());

                // createReservation falla con 409 vehicle-not-available (currentState: IN_USE)
                HttpResponse<String> blocked = inst.post(
                        "/reservations", userToken(userA), UUID.randomUUID().toString(), Map.of("vehicleId", veh));
                assertEquals(409, blocked.statusCode(), blocked.body());
                assertEquals("/problems/vehicle-not-available", json(blocked).get("type").asText());
                assertEquals("IN_USE", json(blocked).get("currentState").asText());

                // N5: 24h + 1s después, aunque DynamoDB no haya purgado aún el ítem TTL, createReservation ya no se bloquea
                inst.clock.advance(Duration.ofHours(24).plusSeconds(1));
                HttpResponse<String> allowed = inst.post(
                        "/reservations", userToken(userA), UUID.randomUUID().toString(), Map.of("vehicleId", veh));
                assertEquals(201, allowed.statusCode(), allowed.body());
            }
        }

        @Test
        void twoReplicasProcessingRideStartedAndRideFinishedConcurrentlyLeaveZeroOrphanMarkers() {
            try (IsolatedInstance inst1 = IsolatedInstance.start(BASE_TIME);
                    RuntimeComponents replica2 = ReservationsApplication.start(inst1.config, inst1.clock)) {
                String user = newUserId();
                String veh = newVehicleId();
                String rideId = newRideId();
                UUID startedEvtId = UUID.randomUUID();
                UUID finishedEvtId = UUID.randomUUID();
                Instant startedAt = inst1.clock.instant();
                Instant finishedAt = startedAt.plusSeconds(120);

                // Enviamos ambos eventos casi simultáneamente a la misma cola consumida por 2 réplicas
                sendRawToQueue(
                        inst1.queueUrl,
                        rideStartedJson(startedEvtId, rideId, veh, "BIKE", user, null, "tafira", startedAt, UUID.randomUUID()));
                sendRawToQueue(
                        inst1.queueUrl,
                        rideFinishedJson(finishedEvtId, rideId, veh, "BIKE", user, "tafira", "triana", startedAt, finishedAt, UUID.randomUUID()));

                awaitCondition("both events processed", () -> {
                    Map<String, AttributeValue> p1 = readDynamoItem(inst1.table, ReservationsTable.processedKey(startedEvtId.toString()));
                    Map<String, AttributeValue> p2 = readDynamoItem(inst1.table, ReservationsTable.processedKey(finishedEvtId.toString()));
                    return p1 != null && !p1.isEmpty() && p2 != null && !p2.isEmpty();
                });

                // Cero marcadores huérfanos y lápida RIDE_ENDED# con TTL 7 días
                Map<String, AttributeValue> marker = readDynamoItem(inst1.table, ReservationsTable.vehicleRideKey(veh));
                assertTrue(marker == null || marker.isEmpty(), "No orphan VEHICLE#RIDE marker allowed");

                Map<String, AttributeValue> tombstone = readDynamoItem(inst1.table, ReservationsTable.rideEndedKey(rideId));
                assertFalse(tombstone == null || tombstone.isEmpty());
                long ttl = Long.parseLong(tombstone.get("expiresAt").n());
                long expectedTtl = inst1.clock.instant().plus(Duration.ofDays(7)).getEpochSecond();
                assertTrue(Math.abs(ttl - expectedTtl) <= 10, "RIDE_ENDED# TTL must be ~7 days");
                assertTrue(replica2.port() > 0);
            }
        }

        @Test
        void staleRideStartedAfterRideFinishedOrBeyond30sDoesNotTouchSubsequentReservationC1N1() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String user = newUserId();
                String v1 = newVehicleId();
                String v2 = newVehicleId();
                AVAILABILITY.putVehicle(v1, "BIKE", "tafira", "AVAILABLE");
                AVAILABILITY.putVehicle(v2, "SCOOTER", "tafira", "AVAILABLE");

                // Escenario C1: llega RideFinished primero, luego usuario crea reserva en v1, luego llega RideStarted tardío
                String ride1 = newRideId();
                UUID finId = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideFinishedJson(finId, ride1, v1, "BIKE", user, "tafira", "tafira",
                                BASE_TIME.minusSeconds(300), BASE_TIME.minusSeconds(10), UUID.randomUUID()));
                awaitCondition("RideFinished processed", () -> !readDynamoItem(inst.table, ReservationsTable.processedKey(finId.toString())).isEmpty());

                String resAfterFinish = json(inst.post("/reservations", userToken(user), UUID.randomUUID().toString(), Map.of("vehicleId", v1)))
                        .get("reservationId").asText();

                UUID lateStartId = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(lateStartId, ride1, v1, "BIKE", user, null, "tafira",
                                BASE_TIME.minusSeconds(300), UUID.randomUUID()));
                awaitCondition("late RideStarted processed", () -> !readDynamoItem(inst.table, ReservationsTable.processedKey(lateStartId.toString())).isEmpty());

                assertEquals("ACTIVE", json(inst.get("/reservations/" + resAfterFinish, userToken(user))).get("status").asText());

                // Escenario N1 (sin RideFinished): reserva propia creada > 30s tras startedAt no se convierte
                String user2 = newUserId();
                inst.clock.advance(Duration.ofSeconds(40));
                String resLateN1 = json(inst.post("/reservations", userToken(user2), UUID.randomUUID().toString(), Map.of("vehicleId", v2)))
                        .get("reservationId").asText();
                UUID n1EventId = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(n1EventId, newRideId(), v2, "SCOOTER", user2, null, "tafira",
                                BASE_TIME, UUID.randomUUID()));
                awaitCondition("N1 event processed", () -> !readDynamoItem(inst.table, ReservationsTable.processedKey(n1EventId.toString())).isEmpty());
                assertEquals("ACTIVE", json(inst.get("/reservations/" + resLateN1, userToken(user2))).get("status").asText());
            }
        }

        @Test
        void race6SweepBeatsDelayedRideStartedKeepingExpiredAndWritingMarkerA2() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                String user = newUserId();
                String veh = newVehicleId();
                AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");

                String resId = json(inst.post("/reservations", userToken(user), UUID.randomUUID().toString(), Map.of("vehicleId", veh)))
                        .get("reservationId").asText();

                // El barrido expira la reserva antes de que llegue RideStarted
                inst.clock.advance(Duration.ofMinutes(15));
                assertEquals(1, json(inst.post("/reservations/expirations", serviceExpirationToken(), null, null)).get("expiredCount").asInt());

                String rideId = newRideId();
                UUID evtId = UUID.randomUUID();
                sendRawToQueue(
                        inst.queueUrl,
                        rideStartedJson(evtId, rideId, veh, "SCOOTER", user, resId, "tafira",
                                BASE_TIME.plus(Duration.ofMinutes(14)), UUID.randomUUID()));

                awaitCondition("delayed RideStarted processed", () -> !readDynamoItem(inst.table, ReservationsTable.processedKey(evtId.toString())).isEmpty());
                assertEquals("EXPIRED", json(inst.get("/reservations/" + resId, userToken(user))).get("status").asText());
                assertEquals(rideId, readDynamoItem(inst.table, ReservationsTable.vehicleRideKey(veh)).get("rideId").s());
            }
        }

        @Test
        void outboxRelayPublishesPendingEventsAndSqsHandlesDuplicatesIgnoredAndMalformedToDlq() {
            try (IsolatedInstance inst = IsolatedInstance.start(BASE_TIME)) {
                // 1. Outbox relay: inserta un ítem OUTBOX# simulando fallo inicial de SNS y ejecuta relayOutboxNow()
                String resId = "res-relay-" + UUID.randomUUID().toString().substring(0, 8);
                UUID outboxEvtId = UUID.randomUUID();
                UUID corrId = UUID.randomUUID();
                String envelope = """
                        {"eventId":"%s","timestamp":"2026-11-15T14:00:00.000Z","source":"urbanmove.reservations","eventType":"VehicleReserved","schemaVersion":"1.0.0","correlationId":"%s","payload":{"reservationId":"%s","vehicleId":"veh-relay-1","vehicleType":"BIKE","userId":"usr-relay-1","zoneId":"tafira","expiresAt":"2026-11-15T14:15:00.000Z"}}
                        """.formatted(outboxEvtId, corrId, resId).trim();
                DYNAMO.putItem(r -> r.tableName(inst.table).item(Map.of(
                        ReservationsTable.PK, AttributeValue.fromS(ReservationsTable.outboxKey(outboxEvtId.toString())),
                        ReservationsTable.GSI1_PK, AttributeValue.fromS(ReservationsTable.OUTBOX_PARTITION),
                        ReservationsTable.GSI1_SK, AttributeValue.fromS("2026-11-15T14:00:00.000Z#" + outboxEvtId),
                        "eventId", AttributeValue.fromS(outboxEvtId.toString()),
                        "eventType", AttributeValue.fromS("VehicleReserved"),
                        "correlationId", AttributeValue.fromS(corrId.toString()),
                        "envelope", AttributeValue.fromS(envelope))));

                int relayed = inst.app.relayOutboxNow();
                assertEquals(1, relayed);
                JsonNode relayedEvent = awaitPublishedEvents(resId, 1).get(0);
                assertEventMatchesContract(relayedEvent);
                assertTrue(readDynamoItem(inst.table, ReservationsTable.outboxKey(outboxEvtId.toString())).isEmpty());

                // 2. Duplicado + evento no consumido -> ACK; JSON roto -> DLQ
                UUID dupId = UUID.randomUUID();
                String dupBody = rideFinishedJson(
                        dupId, newRideId(), newVehicleId(), "BIKE", newUserId(),
                        "tafira", "triana", BASE_TIME, BASE_TIME.plusSeconds(60), UUID.randomUUID());
                sendRawToQueue(inst.queueUrl, dupBody);
                sendRawToQueue(inst.queueUrl, dupBody);
                sendRawToQueue(inst.queueUrl, """
                        {"eventId":"%s","timestamp":"2026-11-15T14:00:00.000Z","source":"urbanmove.identity","eventType":"UserRegistered","schemaVersion":"1.0.0","correlationId":"%s","payload":{}}
                        """.formatted(UUID.randomUUID(), UUID.randomUUID()));

                String poisonMarker = "poison-" + UUID.randomUUID();
                sendRawToQueue(inst.queueUrl, "{not-valid-json:" + poisonMarker);

                String dlqBody = awaitDlqMessageContaining(inst.dlqUrl, poisonMarker);
                assertTrue(dlqBody.contains(poisonMarker));
                assertFalse(readDynamoItem(inst.table, ReservationsTable.processedKey(dupId.toString())).isEmpty());
            }
        }
    }

    @Nested
    class BoundedAdminListing {

        @Test
        void adminListingUsesGsi3AndGsi1WithBoundedReadsNoScanAndSameMillisecondDeterminism() {
            String table = "urbanmove-reservations-list-it-" + UUID.randomUUID().toString().substring(0, 8);
            ReservationsTable.createIfMissing(DYNAMO, table);
            try {
                Instant now = Instant.parse("2026-11-15T14:00:00.000Z");
                UUID corr = UUID.randomUUID();
                List<String> expectedAdminOrder = new ArrayList<>();
                List<String> expectedActiveOrder = new ArrayList<>();

                // Dos ítems en el MISMO milisegundo en el día actual (res-tie-b > res-tie-a en orden descendente)
                Instant tieInstant = Instant.parse("2026-11-15T13:55:00.000Z");
                ActiveReservation tieB = new ActiveReservation(
                        new ReservationDetails(
                                new ReservationId("res-tie-b"), new VehicleId("veh-tie-b"), VehicleType.SCOOTER, new UserId("usr-tie-b"), new ZoneId("tafira"),
                                new ReservationWindow(tieInstant, tieInstant.plus(Duration.ofMinutes(15))), corr),
                        1L);
                ActiveReservation tieA = new ActiveReservation(
                        new ReservationDetails(
                                new ReservationId("res-tie-a"), new VehicleId("veh-tie-a"), VehicleType.BIKE, new UserId("usr-tie-a"), new ZoneId("tafira"),
                                new ReservationWindow(tieInstant, tieInstant.plus(Duration.ofMinutes(15))), corr),
                        1L);
                DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(tieA)));
                DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(tieB)));
                expectedAdminOrder.add("res-tie-b");
                expectedAdminOrder.add("res-tie-a");
                expectedActiveOrder.add("res-tie-b");
                expectedActiveOrder.add("res-tie-a");

                // 30 reservas hoy (activas no vencidas + canceladas)
                for (int i = 29; i >= 0; i--) {
                    Instant reservedAt = Instant.parse("2026-11-15T13:50:00.000Z").minusSeconds((29 - i) * 10L);
                    String id = String.format("res-d0-%02d", i);
                    Reservation res = (i % 2 == 0)
                            ? new ActiveReservation(
                                    new ReservationDetails(
                                            new ReservationId(id), new VehicleId("veh-d0-" + i), VehicleType.SCOOTER, new UserId("usr-d0-" + i), new ZoneId("tafira"),
                                            new ReservationWindow(reservedAt, reservedAt.plus(Duration.ofMinutes(15))), corr),
                                    1L)
                            : new CancelledReservation(
                                    new ReservationDetails(
                                            new ReservationId(id), new VehicleId("veh-d0-" + i), VehicleType.BIKE, new UserId("usr-d0-" + i), new ZoneId("triana"),
                                            new ReservationWindow(reservedAt, reservedAt.plus(Duration.ofMinutes(15))), corr),
                                    2L, reservedAt.plusSeconds(30), Optional.empty());
                    DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(res)));
                    expectedAdminOrder.add(id);
                    if (res instanceof ActiveReservation && res.expiresAt().isAfter(now)) {
                        expectedActiveOrder.add(id);
                    }
                }

                // 10 reservas activas YA VENCIDAS en día actual (en gsi1 con holdExpiresAt <= now)
                for (int i = 9; i >= 0; i--) {
                    Instant reservedAt = Instant.parse("2026-11-15T10:00:00.000Z").minusSeconds((9 - i) * 10L);
                    String id = String.format("res-exp-%02d", i);
                    ActiveReservation expiredActive = new ActiveReservation(
                            new ReservationDetails(
                                    new ReservationId(id), new VehicleId("veh-exp-" + i), VehicleType.BIKE, new UserId("usr-exp-" + i), new ZoneId("tafira"),
                                    new ReservationWindow(reservedAt, reservedAt.plus(Duration.ofMinutes(15))), corr),
                            1L);
                    DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(expiredActive)));
                    expectedAdminOrder.add(id);
                }

                // Hueco de 3 días vacíos (14, 13, 12 nov) y 8 reservas el 11 nov (dentro de listHistoryDays=6)
                for (int i = 7; i >= 0; i--) {
                    Instant reservedAt = Instant.parse("2026-11-11T12:00:00.000Z").minusSeconds((7 - i) * 10L);
                    String id = String.format("res-d4-%02d", i);
                    ExpiredReservation older = new ExpiredReservation(
                            new ReservationDetails(
                                    new ReservationId(id), new VehicleId("veh-d4-" + i), VehicleType.SCOOTER, new UserId("usr-d4-" + i), new ZoneId("triana"),
                                    new ReservationWindow(reservedAt, reservedAt.plus(Duration.ofMinutes(15))), corr),
                            2L, reservedAt.plus(Duration.ofMinutes(15)));
                    DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(older)));
                    expectedAdminOrder.add(id);
                }

                // 1 reserva fuera de la ventana listHistoryDays=6 (2026-11-01): no debe aparecer
                Instant outOfWindow = Instant.parse("2026-11-01T10:00:00.000Z");
                DYNAMO.putItem(r -> r.tableName(table).item(ReservationItems.toItem(new ExpiredReservation(
                        new ReservationDetails(
                                new ReservationId("res-too-old"), new VehicleId("veh-old"), VehicleType.BIKE, new UserId("usr-old"), new ZoneId("tafira"),
                                new ReservationWindow(outOfWindow, outOfWindow.plus(Duration.ofMinutes(15))), corr),
                        2L, outOfWindow.plus(Duration.ofMinutes(15))))));

                AtomicInteger itemsReadInPage = new AtomicInteger();
                AtomicInteger scanCalls = new AtomicInteger();
                DynamoDbClient countingDynamo = (DynamoDbClient) Proxy.newProxyInstance(
                        DynamoDbClient.class.getClassLoader(),
                        new Class<?>[] {DynamoDbClient.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("scan")) {
                                scanCalls.incrementAndGet();
                            }
                            Object result = method.invoke(DYNAMO, args);
                            if (method.getName().equals("query") && result instanceof QueryResponse qr) {
                                itemsReadInPage.addAndGet(qr.count());
                            }
                            return result;
                        });

                int maxItemsExamined = 10;
                int maxDaysVisited = 2;
                DynamoReservationReader reader = new DynamoReservationReader(
                        countingDynamo, table, 6, maxItemsExamined, maxDaysVisited);

                // 1. Recorrido admin global sobre gsi3 con limit=5 y presupuesto acotado (incluye cruce de hueco de días)
                List<String> collectedAdmin = new ArrayList<>();
                Optional<String> cursor = Optional.empty();
                int pages = 0;
                boolean sawPartialOrEmptyDayBoundaryPage = false;
                do {
                    itemsReadInPage.set(0);
                    ReservationReader.ListOutcome outcome = reader.list(new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(5, cursor),
                            now);
                    assertTrue(outcome instanceof ReservationReader.ListOutcome.Listed, "Unexpected outcome: " + outcome);
                    ListReservations.Page page = ((ReservationReader.ListOutcome.Listed) outcome).page();
                    assertTrue(
                            itemsReadInPage.get() <= maxItemsExamined,
                            "Expected bounded DynamoDB reads per page <= " + maxItemsExamined + ", got " + itemsReadInPage.get());
                    if (page.items().size() < 5 && page.nextCursor().isPresent()) {
                        sawPartialOrEmptyDayBoundaryPage = true;
                    }
                    page.items().forEach(r -> collectedAdmin.add(r.reservationId().value()));
                    cursor = page.nextCursor();
                    pages++;
                    assertTrue(pages < 50, "Pagination did not terminate");
                } while (cursor.isPresent());

                assertEquals(0, scanCalls.get(), "Admin listing must never invoke DynamoDB Scan");
                assertTrue(sawPartialOrEmptyDayBoundaryPage, "Expected a partial/day-boundary page when crossing empty days");
                assertEquals(expectedAdminOrder, collectedAdmin);
                assertEquals(collectedAdmin.size(), new HashSet<>(collectedAdmin).size(), "No duplicate reservations");

                // 2. Paginación con limit=1 sobre los dos ítems en el mismo milisegundo (ni saltos ni duplicados)
                ReservationReader.ListOutcome tiePage1Out = reader.list(new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                        new PageRequest(1, Optional.empty()),
                        now);
                ListReservations.Page tiePage1 = ((ReservationReader.ListOutcome.Listed) tiePage1Out).page();
                assertEquals(List.of("res-tie-b"), tiePage1.items().stream().map(r -> r.reservationId().value()).toList());
                assertTrue(tiePage1.nextCursor().isPresent());

                ReservationReader.ListOutcome tiePage2Out = reader.list(new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                        new PageRequest(1, tiePage1.nextCursor()),
                        now);
                ListReservations.Page tiePage2 = ((ReservationReader.ListOutcome.Listed) tiePage2Out).page();
                assertEquals(List.of("res-tie-a"), tiePage2.items().stream().map(r -> r.reservationId().value()).toList());

                // 3. Listado ACTIVE global sobre gsi1 (gsi1sk > "<now>#~"): lecturas acotadas y excluye vencidas
                List<String> collectedActive = new ArrayList<>();
                Optional<String> activeCursor = Optional.empty();
                Optional<String> firstActiveCursor = Optional.empty();
                int activePages = 0;
                do {
                    itemsReadInPage.set(0);
                    ReservationReader.ListOutcome outcome = reader.list(new ReservationFilter(Set.of(ReservationFilter.State.ACTIVE), Optional.empty(), Optional.empty(), Optional.empty()),
                            new PageRequest(3, activeCursor),
                            now);
                    assertTrue(outcome instanceof ReservationReader.ListOutcome.Listed);
                    ListReservations.Page page = ((ReservationReader.ListOutcome.Listed) outcome).page();
                    assertTrue(
                            itemsReadInPage.get() <= maxItemsExamined,
                            "Expected bounded gsi1 reads per page <= " + maxItemsExamined + ", got " + itemsReadInPage.get());
                    page.items().forEach(r -> collectedActive.add(r.reservationId().value()));
                    if (firstActiveCursor.isEmpty() && page.nextCursor().isPresent()) {
                        firstActiveCursor = page.nextCursor();
                    }
                    activeCursor = page.nextCursor();
                    activePages++;
                    assertTrue(activePages < 30, "Active pagination did not terminate");
                } while (activeCursor.isPresent());

                assertEquals(0, scanCalls.get());
                assertEquals(expectedActiveOrder, collectedActive);

                // 4. Cursor de modo incorrecto (cursor gsi1 usado en gsi3) debe rechazarse como InvalidCursor
                assertTrue(firstActiveCursor.isPresent());
                ReservationReader.ListOutcome crossMode = reader.list(new ReservationFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty()),
                        new PageRequest(5, firstActiveCursor),
                        now);
                assertTrue(crossMode instanceof ReservationReader.ListOutcome.InvalidCursor);
            } finally {
                DYNAMO.deleteTable(r -> r.tableName(table));
            }
        }
    }

    @Nested
    class TransactionalClientRequestTokenIdempotency {

        @Test
        void lostResponseAfterCommitRetriesWithSameClientRequestTokenForCreateAndExpire() {
            String table = "urbanmove-reservations-crt-it-" + UUID.randomUUID().toString().substring(0, 8);
            ReservationsTable.createIfMissing(DYNAMO, table);

            AtomicBoolean dropNextTransactResponse = new AtomicBoolean(false);
            AtomicInteger transactHttpCalls = new AtomicInteger(0);
            SdkHttpClient realHttp = AwsClients.httpClient();
            SdkHttpClient droppingHttp = new SdkHttpClient() {
                @Override
                public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
                    ExecutableHttpRequest delegate = realHttp.prepareRequest(request);
                    boolean isTransact = request.httpRequest()
                            .firstMatchingHeader("X-Amz-Target")
                            .map(target -> target.endsWith(".TransactWriteItems"))
                            .orElse(false);
                    if (!isTransact) {
                        return delegate;
                    }
                    return new ExecutableHttpRequest() {
                        @Override
                        public HttpExecuteResponse call() throws IOException {
                            transactHttpCalls.incrementAndGet();
                            HttpExecuteResponse response = delegate.call();
                            if (dropNextTransactResponse.compareAndSet(true, false)) {
                                response.responseBody().ifPresent(body -> {
                                    try {
                                        body.close();
                                    } catch (IOException _) {
                                        // Ignorado al simular pérdida de respuesta.
                                    }
                                });
                                throw new IOException("Simulated lost response after DynamoDB commit");
                            }
                            return response;
                        }

                        @Override
                        public void abort() {
                            delegate.abort();
                        }
                    };
                }

                @Override
                public String clientName() {
                    return "dropping-test-http";
                }

                @Override
                public void close() {
                    realHttp.close();
                }
            };

            MutableClock clock = new MutableClock(BASE_TIME);
            ObjectMapper mapper = new ObjectMapper();
            try (DynamoDbClient retryingDynamo = AwsClients.dynamoDb(REGION, Optional.of(ENDPOINT), droppingHttp)) {
                TransactionItems items = new TransactionItems(table, new EventEnvelopes(mapper));
                DynamoReservationReader reader = new DynamoReservationReader(retryingDynamo, table);
                DynamoReservationWriter writer = new DynamoReservationWriter(retryingDynamo, table, items);
                DynamoExpirationWriter expirationWriter = new DynamoExpirationWriter(retryingDynamo, table, items);
                DynamoIdempotencyStore idemStore = new DynamoIdempotencyStore(retryingDynamo, table);
                EventDispatcher noopDispatcher = events -> {};

                String veh = newVehicleId();
                String user = newUserId();
                AVAILABILITY.putVehicle(veh, "SCOOTER", "tafira", "AVAILABLE");
                RequestContextHolder contextHolder = new RequestContextHolder();
                HttpAvailabilityCatalog catalog = new HttpAvailabilityCatalog(
                        new HttpClientSettings(
                                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                                Duration.ofSeconds(2),
                                Duration.ofMillis(50),
                                contextHolder),
                        mapper,
                        AVAILABILITY.url());

                CreateReservationUseCase createUseCase = new CreateReservationUseCase(
                        reader,
                        writer,
                        expirationWriter,
                        idemStore,
                        catalog,
                        noopDispatcher,
                        () -> new ReservationId("res-" + UUID.randomUUID()),
                        UUID::randomUUID,
                        clock,
                        Duration.ofMinutes(15));
                ExpireReservationsUseCase expireUseCase =
                        new ExpireReservationsUseCase(
                                new DynamoExpirationCandidates(retryingDynamo, table),
                                expirationWriter,
                                noopDispatcher,
                                UUID::randomUUID,
                                clock,
                                SweepBudget.standard());

                // 1. TX-CREATE confirmada en DynamoDB con respuesta perdida -> reintento SDK devuelve 201 con Location
                RequestParser parser = new RequestParser(mapper);
                ReservationRoutes routes = new ReservationRoutes(
                        new CreateReservationHandler(parser, createUseCase),
                        new ListReservationsHandler(cmd -> {
                            throw new UnsupportedOperationException();
                        }),
                        new GetReservationHandler(parser, cmd -> {
                            throw new UnsupportedOperationException();
                        }),
                        new CancelReservationHandler(parser, cmd -> {
                            throw new UnsupportedOperationException();
                        }),
                        new GetVehicleHoldHandler(parser, cmd -> {
                            throw new UnsupportedOperationException();
                        }),
                        new ExpireReservationsHandler(parser, expireUseCase));
                Javalin api = ReservationsHttpApi.create(
                        mapper,
                        new TokenVerifier(TEST_JWT_SECRET),
                        new HealthCheckHandler("reservations-service", List.of()),
                        contextHolder,
                        routes);
                api.start(0);
                String createdId;
                try {
                    dropNextTransactResponse.set(true);
                    transactHttpCalls.set(0);
                    HttpResponse<String> response = requestOnPort(
                            api.port(),
                            "POST",
                            "/reservations",
                            "Bearer " + userToken(user),
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(),
                            Map.of("vehicleId", veh));
                    assertEquals(201, response.statusCode(), "SDK retry with clientRequestToken must return 201, not 200: " + response.body());
                    createdId = json(response).get("reservationId").asText();
                    assertEquals("/reservations/" + createdId, response.headers().firstValue("Location").orElse(""));
                    assertEquals(2, transactHttpCalls.get(), "Expected initial commit + SDK idempotent retry");
                } finally {
                    api.stop();
                }

                // 2. TX-EXP confirmada en DynamoDB con respuesta perdida -> reintento SDK cuenta la reserva como expirada
                clock.advance(Duration.ofMinutes(16));
                dropNextTransactResponse.set(true);
                transactHttpCalls.set(0);
                ExpireReservations.Result expResult = expireUseCase.execute(
                        new ExpireReservations.Command(
                                new Caller.Service(new ServiceId("svc-reservation-expiration"), RoleSet.of(Role.ADMIN)),
                                50));
                assertTrue(expResult instanceof ExpireReservations.Result.Completed);
                ExpireReservations.BatchSummary summary = ((ExpireReservations.Result.Completed) expResult).summary();
                assertEquals(1, summary.expiredCount(), "SDK retry with clientRequestToken must count reservation as expired");
                assertEquals(List.of(new ReservationId(createdId)), summary.reservationIds());
                assertEquals(2, transactHttpCalls.get(), "Expected initial commit + SDK idempotent retry");
            } finally {
                DYNAMO.deleteTable(r -> r.tableName(table));
            }
        }
    }

    /** Instancia aislada con tabla DynamoDB, cola SQS+DLQ y reloj mutable propios para tests de tiempo y carreras. */
    private static final class IsolatedInstance implements AutoCloseable {
        final String table;
        final String queueUrl;
        final String dlqUrl;
        final MutableClock clock;
        final ServiceConfig config;
        final RuntimeComponents app;

        private IsolatedInstance(
                String table,
                String queueUrl,
                String dlqUrl,
                MutableClock clock,
                ServiceConfig config,
                RuntimeComponents app) {
            this.table = table;
            this.queueUrl = queueUrl;
            this.dlqUrl = dlqUrl;
            this.clock = clock;
            this.config = config;
            this.app = app;
        }

        static IsolatedInstance start(Instant initialTime) {
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            String table = "urbanmove-reservations-it-" + suffix;
            String dlqUrl = SQS.createQueue(r -> r.queueName("res-it-dlq-" + suffix)
                            .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "1")))
                    .queueUrl();
            String dlqArn = SQS.getQueueAttributes(r -> r.queueUrl(dlqUrl)
                            .attributeNames(QueueAttributeName.QUEUE_ARN))
                    .attributes()
                    .get(QueueAttributeName.QUEUE_ARN);
            String redrive = "{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"3\"}";
            String queueUrl = SQS.createQueue(r -> r.queueName("res-it-q-" + suffix)
                            .attributes(Map.of(
                                    QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                                    QueueAttributeName.REDRIVE_POLICY, redrive)))
                    .queueUrl();
            MutableClock clock = new MutableClock(initialTime);
            ServiceConfig config = new ServiceConfig(
                    "reservations-service",
                    0,
                    REGION,
                    ENDPOINT,
                    table,
                    true,
                    TOPIC_ARN,
                    queueUrl,
                    1,
                    AVAILABILITY.url().toString(),
                    15,
                    ServiceConfig.DEFAULT_LIST_HISTORY_DAYS,
                    TEST_JWT_SECRET);
            RuntimeComponents app = ReservationsApplication.start(config, clock);
            return new IsolatedInstance(table, queueUrl, dlqUrl, clock, config, app);
        }

        HttpResponse<String> get(String path, String bearerToken) {
            return request("GET", path, bearerToken, null, null, null);
        }

        HttpResponse<String> post(String path, String bearerToken, String idempotencyKey, Object body) {
            return request("POST", path, bearerToken, idempotencyKey, null, body);
        }

        HttpResponse<String> request(
                String method, String path, String bearerToken, String idempotencyKey, String correlationId, Object body) {
            String auth = bearerToken == null ? null : "Bearer " + bearerToken;
            return requestOnPort(app.port(), method, path, auth, idempotencyKey, correlationId, body);
        }

        @Override
        public void close() {
            app.close();
        }
    }
}
