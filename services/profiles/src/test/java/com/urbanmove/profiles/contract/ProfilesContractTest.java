package com.urbanmove.profiles.contract;

import static com.urbanmove.profiles.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.profiles.integration.ProfilesApiTestSupport;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Tests de contrato OpenAPI 3.1 que validan respuestas HTTP reales frente a profiles.yaml. */
final class ProfilesContractTest extends ProfilesApiTestSupport {

    @Test
    void healthEndpointMatchesContract() {
        HttpResponse<String> response = get("/health", null);
        assertEquals(200, response.statusCode());
        assertResponseMatchesContract("GET", "/health", response);
    }

    @Test
    void getMyProfileResponsesMatchContract() {
        String unknownUser = newUserId();
        HttpResponse<String> notFound = get("/profiles/me", userToken(unknownUser));
        assertEquals(404, notFound.statusCode());
        assertResponseMatchesContract("GET", "/profiles/me", notFound);

        HttpResponse<String> unauthorized = get("/profiles/me", null);
        assertEquals(401, unauthorized.statusCode());
        assertResponseMatchesContract("GET", "/profiles/me", unauthorized);

        HttpResponse<String> forbidden = get("/profiles/me", adminToken());
        assertEquals(403, forbidden.statusCode());
        assertResponseMatchesContract("GET", "/profiles/me", forbidden);

        String activeUser = newUserId();
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), activeUser, "contract-get@example.com", "Contract User", "user"));
        awaitActiveProfile(activeUser);

        HttpResponse<String> ok = get("/profiles/me", userToken(activeUser));
        assertEquals(200, ok.statusCode());
        assertResponseMatchesContract("GET", "/profiles/me", ok);
    }

    @Test
    void patchMyProfileResponsesMatchContract() {
        HttpResponse<String> unauthorized = patch("/profiles/me", null, Map.of("version", 1));
        assertEquals(401, unauthorized.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", unauthorized);

        HttpResponse<String> forbidden = patch("/profiles/me", adminToken(), Map.of("version", 1));
        assertEquals(403, forbidden.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", forbidden);

        String missingUser = newUserId();
        HttpResponse<String> notFound = patch("/profiles/me", userToken(missingUser), Map.of("version", 1));
        assertEquals(404, notFound.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", notFound);

        String userId = newUserId();
        String jwt = userToken(userId);
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "contract-patch@example.com", "Patch User", "user"));
        awaitActiveProfile(userId);

        HttpResponse<String> validation = patch("/profiles/me", jwt, "{\"version\":0,\"fullName\":null,\"bad\":1}");
        assertEquals(400, validation.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", validation);

        HttpResponse<String> unknownZone = patch(
                "/profiles/me", jwt, Map.of("version", 1, "homeZoneId", "unknown-zone"));
        assertEquals(400, unknownZone.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", unknownZone);

        HttpResponse<String> ok = patch(
                "/profiles/me",
                jwt,
                Map.of(
                        "version", 1,
                        "fullName", "Patch Updated",
                        "phone", "+34 612 345 678",
                        "preferredVehicleType", "BIKE",
                        "homeZoneId", "tafira",
                        "notificationsEnabled", false));
        assertEquals(200, ok.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", ok);

        HttpResponse<String> concurrent = patch("/profiles/me", jwt, Map.of("version", 1, "fullName", "Stale"));
        assertEquals(409, concurrent.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", concurrent);

        ZONES.down(true);
        try {
            HttpResponse<String> unavailable = patch(
                    "/profiles/me", jwt, Map.of("version", 2, "homeZoneId", "triana"));
            assertEquals(503, unavailable.statusCode());
            assertResponseMatchesContract("PATCH", "/profiles/me", unavailable);
        } finally {
            ZONES.down(false);
        }

        HttpResponse<String> deleted = delete("/profiles/me", jwt);
        assertEquals(204, deleted.statusCode());
        assertResponseMatchesContract("DELETE", "/profiles/me", deleted);

        HttpResponse<String> invalidState = patch("/profiles/me", jwt, Map.of("version", 3, "fullName", "After"));
        assertEquals(409, invalidState.statusCode());
        assertResponseMatchesContract("PATCH", "/profiles/me", invalidState);
    }

    @Test
    void deleteMyProfileAndGetProfileByUserIdResponsesMatchContract() {
        HttpResponse<String> deleteUnauthorized = delete("/profiles/me", null);
        assertEquals(401, deleteUnauthorized.statusCode());
        assertResponseMatchesContract("DELETE", "/profiles/me", deleteUnauthorized);

        HttpResponse<String> deleteForbidden = delete("/profiles/me", adminToken());
        assertEquals(403, deleteForbidden.statusCode());
        assertResponseMatchesContract("DELETE", "/profiles/me", deleteForbidden);

        String userId = newUserId();
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), userId, "contract-admin@example.com", "Admin View", "user"));
        awaitActiveProfile(userId);

        HttpResponse<String> adminActive = get("/profiles/" + userId, adminToken());
        assertEquals(200, adminActive.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", adminActive);

        HttpResponse<String> badUserId = get("/profiles/not-a-user-id", adminToken());
        assertEquals(400, badUserId.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", badUserId);

        HttpResponse<String> adminUnauthorized = get("/profiles/" + userId, null);
        assertEquals(401, adminUnauthorized.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", adminUnauthorized);

        HttpResponse<String> adminServiceForbidden = get("/profiles/" + userId, serviceAdminToken());
        assertEquals(403, adminServiceForbidden.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", adminServiceForbidden);

        HttpResponse<String> adminNotFound = get("/profiles/" + newUserId(), adminToken());
        assertEquals(404, adminNotFound.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", adminNotFound);

        HttpResponse<String> deleteOk = delete("/profiles/me", userToken(userId));
        assertEquals(204, deleteOk.statusCode());
        assertResponseMatchesContract("DELETE", "/profiles/me", deleteOk);

        HttpResponse<String> adminDeleted = get("/profiles/" + userId, adminToken());
        assertEquals(200, adminDeleted.statusCode());
        assertResponseMatchesContract("GET", "/profiles/{userId}", adminDeleted);
    }
}
