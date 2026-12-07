package com.urbanmove.profiles.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/** Tests de integración extremo a extremo del servicio profiles sobre LocalStack 4.14.0 y FakeZones. */
final class ProfilesApiIntegrationTest extends ProfilesApiTestSupport {

    @Test
    void consumesUserRegisteredFromSnsAndProjectsInitialActiveProfile() {
        String userId = newUserId();
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "laura@example.com", "Laura Santana", "user"));

        JsonNode profile = awaitActiveProfile(userId);

        assertEquals(userId, profile.get("userId").asText());
        assertEquals("laura@example.com", profile.get("email").asText());
        assertEquals("Laura Santana", profile.get("fullName").asText());
        assertTrue(profile.get("phone").isNull());
        assertTrue(profile.get("preferredVehicleType").isNull());
        assertTrue(profile.get("homeZoneId").isNull());
        assertTrue(profile.get("notificationsEnabled").asBoolean());
        assertEquals("ACTIVE", profile.get("status").asText());
        assertEquals(1L, profile.get("version").asLong());
        assertTrue(profile.get("deletedAt").isNull());
    }

    @Test
    void ignoresDuplicateUserRegisteredWithoutOverwritingUserEdits() {
        String userId = newUserId();
        UUID eventId = UUID.randomUUID();
        String rawEvent = userRegisteredEvent(eventId, userId, "ana@example.com", "Ana Original", "user");
        publishToBus("UserRegistered", rawEvent);
        awaitActiveProfile(userId);

        HttpResponse<String> patched = patch(
                "/profiles/me",
                userToken(userId),
                Map.of("version", 1, "fullName", "Ana Editada", "notificationsEnabled", false));
        assertEquals(200, patched.statusCode());
        assertEquals(2L, json(patched).get("version").asLong());

        // Redeliver exact same eventId via SQS/SNS.
        publishToBus("UserRegistered", rawEvent);
        awaitQueueBarrier();

        HttpResponse<String> current = get("/profiles/me", userToken(userId));
        assertEquals(200, current.statusCode());
        JsonNode body = json(current);
        assertEquals("Ana Editada", body.get("fullName").asText());
        assertFalse(body.get("notificationsEnabled").asBoolean());
        assertEquals(2L, body.get("version").asLong());
    }

    @Test
    void nonConsumedEventIsAckedAndDoesNotGoToDlq() {
        String marker = "veh-ignored-" + UUID.randomUUID().toString().substring(0, 8);
        String vehiclePurchased = """
                {
                  "eventId": "%s",
                  "timestamp": "2026-11-15T10:30:00.000Z",
                  "source": "urbanmove.acquisitions",
                  "eventType": "VehiclePurchased",
                  "schemaVersion": "1.0.0",
                  "correlationId": "%s",
                  "payload": {
                    "vehicleId": "%s",
                    "vehicleType": "SCOOTER",
                    "initialZoneId": "tafira"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), marker);

        publishToBus("VehiclePurchased", vehiclePurchased);
        awaitQueueBarrier();

        List<String> dlqBodies = peekDlqMessages();
        assertTrue(dlqBodies.stream().noneMatch(body -> body.contains(marker)));
    }

    @Test
    void brokenJsonAndInvalidPayloadLandInDlqAfterThreeReceives() {
        String brokenMarker = "broken-" + UUID.randomUUID().toString().substring(0, 8);
        sendRawToQueue("{not-valid-json-" + brokenMarker);

        String invalidEmailUser = newUserId();
        String invalidPayload = userRegisteredEvent(
                UUID.randomUUID(), invalidEmailUser, "not-an-email", "Bad User", "user");
        sendRawToQueue(invalidPayload);

        String brokenFromDlq = awaitDlqMessageContaining(brokenMarker);
        assertTrue(brokenFromDlq.contains(brokenMarker));

        String invalidFromDlq = awaitDlqMessageContaining(invalidEmailUser);
        assertTrue(invalidFromDlq.contains(invalidEmailUser));
    }

    @Test
    void deleteBeforeUserRegisteredCreatesTombstoneAndLateEventDoesNotResurrectPii() {
        String userId = newUserId();
        String userJwt = userToken(userId);

        HttpResponse<String> deleted = delete("/profiles/me", userJwt);
        assertEquals(204, deleted.statusCode());
        assertEquals("", deleted.body());

        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "ghost@example.com", "Ghost User", "user"));
        awaitQueueBarrier();

        assertEquals(404, get("/profiles/me", userJwt).statusCode());

        HttpResponse<String> audit = get("/profiles/" + userId, adminToken());
        assertEquals(200, audit.statusCode());
        JsonNode body = json(audit);
        assertEquals("DELETED", body.get("status").asText());
        assertTrue(body.get("email").isNull());
        assertTrue(body.get("fullName").isNull());
        assertTrue(body.get("phone").isNull());
        assertTrue(body.get("preferredVehicleType").isNull());
        assertTrue(body.get("homeZoneId").isNull());
        assertFalse(body.get("notificationsEnabled").asBoolean());
        assertFalse(body.get("deletedAt").isNull());
    }

    @Test
    void patchSupportsPartialUpdateClearOptionalValidationErrorsOptimisticLockingAndDeletedConflict() {
        String userId = newUserId();
        String jwt = userToken(userId);
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "carlos@example.com", "Carlos Ruiz", "user"));
        awaitActiveProfile(userId);

        // Partial update setting optional fields.
        HttpResponse<String> firstPatch = patch(
                "/profiles/me",
                jwt,
                Map.of(
                        "version", 1,
                        "phone", "+34 612 345 678",
                        "preferredVehicleType", "SCOOTER",
                        "homeZoneId", "tafira"));
        assertEquals(200, firstPatch.statusCode());
        JsonNode v2 = json(firstPatch);
        assertEquals(2L, v2.get("version").asLong());
        assertEquals("Carlos Ruiz", v2.get("fullName").asText());
        assertEquals("+34 612 345 678", v2.get("phone").asText());
        assertEquals("SCOOTER", v2.get("preferredVehicleType").asText());
        assertEquals("tafira", v2.get("homeZoneId").asText());

        // Clear optional fields using explicit null.
        Map<String, Object> clearBody = new HashMap<>();
        clearBody.put("version", 2);
        clearBody.put("phone", null);
        clearBody.put("preferredVehicleType", null);
        clearBody.put("homeZoneId", null);
        HttpResponse<String> cleared = patch("/profiles/me", jwt, clearBody);
        assertEquals(200, cleared.statusCode());
        JsonNode v3 = json(cleared);
        assertEquals(3L, v3.get("version").asLong());
        assertTrue(v3.get("phone").isNull());
        assertTrue(v3.get("preferredVehicleType").isNull());
        assertTrue(v3.get("homeZoneId").isNull());

        // Validation errors accumulated together (unknown field + null on fullName & notificationsEnabled).
        HttpResponse<String> invalid = patch(
                "/profiles/me",
                jwt,
                "{\"version\":3,\"fullName\":null,\"notificationsEnabled\":null,\"extra\":123}");
        assertEquals(400, invalid.statusCode());
        JsonNode invalidBody = json(invalid);
        assertEquals("/problems/validation", invalidBody.get("type").asText());
        Set<String> errorFields = StreamSupport.stream(invalidBody.get("errors").spliterator(), false)
                .map(node -> node.get("field").asText())
                .collect(Collectors.toSet());
        assertEquals(Set.of("fullName", "notificationsEnabled", "extra"), errorFields);

        // Stale version -> 409 /problems/concurrent-update.
        HttpResponse<String> stale = patch("/profiles/me", jwt, Map.of("version", 1, "fullName", "Stale"));
        assertEquals(409, stale.statusCode());
        assertEquals("/problems/concurrent-update", json(stale).get("type").asText());

        // Deleted profile -> 409 /problems/invalid-state-transition.
        assertEquals(204, delete("/profiles/me", jwt).statusCode());
        HttpResponse<String> onDeleted = patch("/profiles/me", jwt, Map.of("version", 4, "fullName", "Nope"));
        assertEquals(409, onDeleted.statusCode());
        JsonNode conflict = json(onDeleted);
        assertEquals("/problems/invalid-state-transition", conflict.get("type").asText());
        assertEquals("DELETED", conflict.get("currentState").asText());
        assertEquals("UPDATE_PROFILE", conflict.get("action").asText());
    }

    @Test
    void homeZoneValidationForwardsHeadersRejectsUnknownZoneAndReturns503WhenZonesDown() {
        String userId = newUserId();
        String jwt = userToken(userId);
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "marta@example.com", "Marta Diaz", "user"));
        awaitActiveProfile(userId);

        ZONES.clearLookups();
        String correlationId = UUID.randomUUID().toString();
        HttpResponse<String> validZone = request(
                "PATCH",
                "/profiles/me",
                jwt,
                correlationId,
                Map.of("version", 1, "homeZoneId", "tafira"));
        assertEquals(200, validZone.statusCode());
        assertEquals(correlationId, validZone.headers().firstValue("X-Correlation-Id").orElse(""));
        assertTrue(ZONES.lookups().stream().anyMatch(lookup ->
                "/zones/tafira".equals(lookup.path())
                        && ("Bearer " + jwt).equals(lookup.authorization())
                        && correlationId.equals(lookup.correlationId())));

        // Unknown zone -> 400 /problems/validation on homeZoneId.
        HttpResponse<String> unknownZone = patch(
                "/profiles/me", jwt, Map.of("version", 2, "homeZoneId", "unknown-zone"));
        assertEquals(400, unknownZone.statusCode());
        JsonNode unknownBody = json(unknownZone);
        assertEquals("/problems/validation", unknownBody.get("type").asText());
        assertEquals("homeZoneId", unknownBody.get("errors").get(0).get("field").asText());

        // Zones down -> 503 /problems/dependency-unavailable leaving profile unchanged at version 2.
        ZONES.down(true);
        try {
            HttpResponse<String> unavailable = patch(
                    "/profiles/me", jwt, Map.of("version", 2, "homeZoneId", "triana"));
            assertEquals(503, unavailable.statusCode());
            assertEquals("/problems/dependency-unavailable", json(unavailable).get("type").asText());
        } finally {
            ZONES.down(false);
        }

        JsonNode unchanged = json(get("/profiles/me", jwt));
        assertEquals(2L, unchanged.get("version").asLong());
        assertEquals("tafira", unchanged.get("homeZoneId").asText());
    }

    @Test
    void deleteMyProfileIsIdempotentAndPreservesDeletedAt() {
        String userId = newUserId();
        String jwt = userToken(userId);
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "elena@example.com", "Elena Perez", "user"));
        awaitActiveProfile(userId);

        assertEquals(204, delete("/profiles/me", jwt).statusCode());
        JsonNode firstAudit = json(get("/profiles/" + userId, adminToken()));
        String firstDeletedAt = firstAudit.get("deletedAt").asText();
        long firstVersion = firstAudit.get("version").asLong();

        assertEquals(204, delete("/profiles/me", jwt).statusCode());
        JsonNode secondAudit = json(get("/profiles/" + userId, adminToken()));
        assertEquals(firstDeletedAt, secondAudit.get("deletedAt").asText());
        assertEquals(firstVersion, secondAudit.get("version").asLong());
    }

    @Test
    void getProfileByUserIdEnforcesHumanAdminAndRejectsServiceUsersAndRolelessTokens() {
        String userId = newUserId();
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "diego@example.com", "Diego Leon", "user"));
        awaitActiveProfile(userId);

        // Human admin -> 200 on active profile.
        HttpResponse<String> activeAudit = get("/profiles/" + userId, adminToken());
        assertEquals(200, activeAudit.statusCode());
        assertEquals("ACTIVE", json(activeAudit).get("status").asText());

        // Service token with role admin -> 403.
        assertEquals(403, get("/profiles/" + userId, serviceAdminToken()).statusCode());

        // Human user -> 403.
        assertEquals(403, get("/profiles/" + userId, userToken(userId)).statusCode());

        // Valid token with zero official roles -> 403.
        String noOfficialRole = token(List.of("guest"), "usr-guest", Instant.now().plusSeconds(300));
        assertEquals(403, get("/profiles/" + userId, noOfficialRole).statusCode());
        assertEquals(403, get("/profiles/me", noOfficialRole).statusCode());

        // Delete and verify human admin still sees 200 DELETED with zero PII.
        assertEquals(204, delete("/profiles/me", userToken(userId)).statusCode());
        HttpResponse<String> deletedAudit = get("/profiles/" + userId, adminToken());
        assertEquals(200, deletedAudit.statusCode());
        assertEquals("DELETED", json(deletedAudit).get("status").asText());
        assertTrue(json(deletedAudit).get("email").isNull());
    }

    @Test
    void healthReportsUpWhenAllUpAndStays200UpWhenNonCriticalZonesIsDown() {
        HttpResponse<String> healthy = get("/health", null);
        assertEquals(200, healthy.statusCode());
        JsonNode healthyBody = json(healthy);
        assertEquals("UP", healthyBody.get("status").asText());
        assertEquals("profiles-service", healthyBody.get("service").asText());
        assertEquals("UP", healthyBody.get("checks").get("dynamodb").asText());
        assertEquals("UP", healthyBody.get("checks").get("sqs").asText());
        assertEquals("UP", healthyBody.get("checks").get("zones").asText());

        ZONES.down(true);
        try {
            HttpResponse<String> degraded = get("/health", null);
            assertEquals(200, degraded.statusCode());
            JsonNode degradedBody = json(degraded);
            assertEquals("UP", degradedBody.get("status").asText());
            assertEquals("UP", degradedBody.get("checks").get("dynamodb").asText());
            assertEquals("UP", degradedBody.get("checks").get("sqs").asText());
            assertEquals("DOWN", degradedBody.get("checks").get("zones").asText());
        } finally {
            ZONES.down(false);
        }
    }

    @Test
    void underConcurrencyOnlyOnePatchWithSameVersionSucceeds() throws Exception {
        String userId = newUserId();
        String jwt = userToken(userId);
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "concurrent@example.com", "Concurrent User", "user"));
        awaitActiveProfile(userId);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String candidateName = "Winner " + i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return patch("/profiles/me", jwt, Map.of("version", 1, "fullName", candidateName));
                }));
            }
            ready.await();
            start.countDown();

            int okCount = 0;
            int conflictCount = 0;
            for (Future<HttpResponse<String>> future : futures) {
                HttpResponse<String> response = future.get();
                if (response.statusCode() == 200) {
                    okCount++;
                    assertEquals(2L, json(response).get("version").asLong());
                } else if (response.statusCode() == 409) {
                    conflictCount++;
                    assertEquals("/problems/concurrent-update", json(response).get("type").asText());
                }
            }

            assertEquals(1, okCount, "Exactly one concurrent PATCH with version=1 must succeed");
            assertEquals(7, conflictCount, "The remaining 7 concurrent PATCH calls must fail with 409");
        } finally {
            executor.shutdownNow();
        }

        JsonNode persisted = json(get("/profiles/me", jwt));
        assertEquals(2L, persisted.get("version").asLong());
    }

    @Test
    void serviceTokenGets403Before400OnInvalidPathAndInvalidBody() {
        HttpResponse<String> badPath = get("/profiles/BAD-ID", serviceAdminToken());
        assertEquals(403, badPath.statusCode());
        assertEquals("/problems/forbidden", json(badPath).get("type").asText());

        String serviceUserToken = token(List.of("user", "admin"), "svc-test", Instant.now().plusSeconds(300));
        HttpResponse<String> badBody = patch("/profiles/me", serviceUserToken, "{not-valid-json");
        assertEquals(403, badBody.statusCode());
        assertEquals("/problems/forbidden", json(badBody).get("type").asText());
    }
}
