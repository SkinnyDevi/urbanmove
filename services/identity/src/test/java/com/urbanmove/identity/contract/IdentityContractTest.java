package com.urbanmove.identity.contract;

import static com.urbanmove.identity.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.identity.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.identity.infrastructure.config.IdentityApplication;
import com.urbanmove.identity.infrastructure.config.ServiceConfig;
import com.urbanmove.identity.integration.IdentityApiTestSupport;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Valida respuestas reales HTTP (200/201/204/400/401/403/404/409) y eventos SQS frente a OpenAPI y AsyncAPI. */
class IdentityContractTest extends IdentityApiTestSupport {

    private static final String ADMIN = adminToken();

    @Test
    void healthMatchesContract() {
        assertResponseMatchesContract("GET", "/health", get("/health", null));
    }

    @Test
    void fullAccountLifecycleAndEventMatchContracts() {
        String email = uniqueEmail("contract");
        String password = "StrongPassword2026!";
        String key = UUID.randomUUID().toString();
        Map<String, Object> registerBody = Map.of(
                "email", email, "password", password, "fullName", "Laura Santana");

        // 201 Created + 200 Replay
        HttpResponse<String> registered = request("POST", "/auth/register", null, key, null, registerBody);
        assertEquals(201, registered.statusCode(), registered.body());
        assertResponseMatchesContract("POST", "/auth/register", registered);
        String userId = json(registered).get("userId").asText();

        HttpResponse<String> replayed = request("POST", "/auth/register", null, key, null, registerBody);
        assertEquals(200, replayed.statusCode(), replayed.body());
        assertResponseMatchesContract("POST", "/auth/register", replayed);

        // Evento UserRegistered real recibido en SQS
        JsonNode event = awaitEvents(userId, 1).get(0);
        assertEventMatchesContract(event);

        // POST /auth/login -> 200
        HttpResponse<String> login = loginUser(email, password);
        assertEquals(200, login.statusCode(), login.body());
        assertResponseMatchesContract("POST", "/auth/login", login);
        String userJwt = json(login).get("accessToken").asText();

        // GET /auth/me -> 200
        HttpResponse<String> me = get("/auth/me", userJwt);
        assertEquals(200, me.statusCode(), me.body());
        assertResponseMatchesContract("GET", "/auth/me", me);

        // GET /users, GET /users/{userId}, PUT /users/{userId}/roles -> 200
        assertResponseMatchesContract("GET", "/users", get("/users?status=ACTIVE&limit=10", ADMIN));
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/" + userId, ADMIN));
        HttpResponse<String> updated = put("/users/" + userId + "/roles", ADMIN,
                Map.of("roles", List.of("user", "maintenance")));
        assertEquals(200, updated.statusCode(), updated.body());
        assertResponseMatchesContract("PUT", "/users/{userId}/roles", updated);

        // DELETE /auth/me -> 204 (cuerpo vacío + X-Correlation-Id)
        HttpResponse<String> deleted = delete("/auth/me", userJwt);
        assertEquals(204, deleted.statusCode());
        assertResponseMatchesContract("DELETE", "/auth/me", deleted);

        // GET /users/{userId} de cuenta DELETED (email: null) -> 200
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/" + userId, ADMIN));

        // PUT /users/{userId}/roles sobre cuenta DELETED -> 409 InvalidStateTransitionProblem
        HttpResponse<String> deletedRolesConflict = put("/users/" + userId + "/roles", ADMIN,
                Map.of("roles", List.of("admin")));
        assertEquals(409, deletedRolesConflict.statusCode());
        assertResponseMatchesContract("PUT", "/users/{userId}/roles", deletedRolesConflict);
    }

    @Test
    void errorResponsesMatchContract() {
        String email = uniqueEmail("contract-err");
        String password = "StrongPassword2026!";
        String key = UUID.randomUUID().toString();
        HttpResponse<String> created = request("POST", "/auth/register", null, key, null,
                Map.of("email", email, "password", password, "fullName", "Error Case"));
        String userId = json(created).get("userId").asText();
        String userJwt = json(loginUser(email, password)).get("accessToken").asText();

        // POST /auth/register: 400, 401 (bad Authorization), 409 (email), 409 (idempotency reused)
        assertResponseMatchesContract("POST", "/auth/register",
                request("POST", "/auth/register", null, null, null, Map.of("email", "bad")));
        assertResponseMatchesContract("POST", "/auth/register",
                requestOnPort(APP.port(), "POST", "/auth/register", "Bearer invalid-token",
                        UUID.randomUUID().toString(), null,
                        Map.of("email", uniqueEmail("bad-auth"), "password", password, "fullName", "Test")));
        assertResponseMatchesContract("POST", "/auth/register",
                registerUser(email, password, "Duplicate Email"));
        assertResponseMatchesContract("POST", "/auth/register",
                request("POST", "/auth/register", null, key, null,
                        Map.of("email", uniqueEmail("other"), "password", password, "fullName", "Different")));

        // POST /auth/login: 400, 401
        assertResponseMatchesContract("POST", "/auth/login",
                request("POST", "/auth/login", null, null, null, Map.of("email", "bad")));
        assertResponseMatchesContract("POST", "/auth/login",
                loginUser(email, "WrongPassword!"));

        // GET /auth/me: 401, 403 (token sin roles oficiales), 404
        assertResponseMatchesContract("GET", "/auth/me", get("/auth/me", null));
        HttpResponse<String> meNoRoles = get("/auth/me",
                token(List.of("guest"), "usr-no-roles", Instant.now().plusSeconds(300)));
        assertEquals(403, meNoRoles.statusCode());
        assertResponseMatchesContract("GET", "/auth/me", meNoRoles);
        assertResponseMatchesContract("GET", "/auth/me",
                get("/auth/me", token(List.of("user"), "usr-missing-contract", Instant.now().plusSeconds(300))));

        // DELETE /auth/me: 401, 403, 404
        assertResponseMatchesContract("DELETE", "/auth/me", delete("/auth/me", null));
        assertResponseMatchesContract("DELETE", "/auth/me", delete("/auth/me", ADMIN));
        assertResponseMatchesContract("DELETE", "/auth/me",
                delete("/auth/me", token(List.of("user"), "usr-missing-del", Instant.now().plusSeconds(300))));

        // GET /users: 400, 401, 403
        assertResponseMatchesContract("GET", "/users", get("/users?limit=999&status=INVALID", ADMIN));
        assertResponseMatchesContract("GET", "/users", get("/users", null));
        assertResponseMatchesContract("GET", "/users", get("/users", userJwt));

        // GET /users/{userId}: 400, 401, 403, 404
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/BAD-ID", ADMIN));
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/" + userId, null));
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/" + userId, userJwt));
        assertResponseMatchesContract("GET", "/users/{userId}", get("/users/usr-does-not-exist", ADMIN));

        // PUT /users/{userId}/roles: 400, 401, 403, 404
        assertResponseMatchesContract("PUT", "/users/{userId}/roles",
                put("/users/" + userId + "/roles", ADMIN, Map.of("roles", List.of("invalid"))));
        assertResponseMatchesContract("PUT", "/users/{userId}/roles",
                put("/users/" + userId + "/roles", null, Map.of("roles", List.of("admin"))));
        assertResponseMatchesContract("PUT", "/users/{userId}/roles",
                put("/users/" + userId + "/roles", userJwt, Map.of("roles", List.of("admin"))));
        assertResponseMatchesContract("PUT", "/users/{userId}/roles",
                put("/users/usr-does-not-exist/roles", ADMIN, Map.of("roles", List.of("admin"))));
    }

    @Test
    void lastAdminConflictsMatchContract() {
        String table = "urbanmove-identity-last-admin-ct-" + UUID.randomUUID().toString().substring(0, 8);
        String seedPassword = "DemoSeedPassword2026!";
        ServiceConfig seededConfig = new ServiceConfig(
                "identity-service",
                0,
                REGION,
                ENDPOINT,
                table,
                true,
                TOPIC_ARN,
                3600,
                TEST_JWT_SECRET,
                "classpath:seed/users.json",
                seedPassword);

        try (IdentityApplication seededApp = IdentityApplication.start(seededConfig)) {
            int port = seededApp.port();
            String adminJwt = json(requestOnPort(port, "POST", "/auth/login", null, null, null,
                    Map.of("email", "admin@urbanmove.com", "password", seedPassword)))
                    .get("accessToken").asText();

            // PUT /users/{userId}/roles quitando admin al último admin activo -> 409 /problems/last-admin
            HttpResponse<String> demoteLast = requestOnPort(port, "PUT", "/users/usr-demo-admin/roles",
                    "Bearer " + adminJwt, null, null, Map.of("roles", List.of("user")));
            assertEquals(409, demoteLast.statusCode(), demoteLast.body());
            assertResponseMatchesContract("PUT", "/users/{userId}/roles", demoteLast);

            // Añadir rol user manteniendo admin (sigue siendo el único admin activo) y probar DELETE /auth/me -> 409
            HttpResponse<String> withUserRole = requestOnPort(port, "PUT", "/users/usr-demo-admin/roles",
                    "Bearer " + adminJwt, null, null, Map.of("roles", List.of("user", "admin")));
            assertEquals(200, withUserRole.statusCode(), withUserRole.body());
            String dualJwt = json(requestOnPort(port, "POST", "/auth/login", null, null, null,
                    Map.of("email", "admin@urbanmove.com", "password", seedPassword)))
                    .get("accessToken").asText();

            HttpResponse<String> deleteLast = requestOnPort(
                    port, "DELETE", "/auth/me", "Bearer " + dualJwt, null, null, null);
            assertEquals(409, deleteLast.statusCode(), deleteLast.body());
            assertResponseMatchesContract("DELETE", "/auth/me", deleteLast);
        }
    }
}
