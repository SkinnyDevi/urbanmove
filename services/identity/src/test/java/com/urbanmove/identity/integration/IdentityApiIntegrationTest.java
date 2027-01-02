package com.urbanmove.identity.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.proc.SingleKeyJWSKeySelector;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.usecases.account.RegisterUserUseCase;
import com.urbanmove.identity.infrastructure.aws.AwsClients;
import com.urbanmove.identity.infrastructure.config.IdentityApplication;
import com.urbanmove.identity.infrastructure.config.ServiceConfig;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoUserReader;
import com.urbanmove.identity.infrastructure.out.persistence.transaction.TransactionItems;
import com.urbanmove.identity.infrastructure.out.persistence.writing.DynamoUserRegistrationWriter;
import com.urbanmove.identity.infrastructure.out.security.Pbkdf2PasswordHasher;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

/** Suite de integración completa de `services/identity` contra LocalStack 4.14.0 (DynamoDB, SNS y SQS). */
class IdentityApiIntegrationTest extends IdentityApiTestSupport {

    private static final String ADMIN = adminToken();

    private static boolean isProblemJson(HttpResponse<String> response) {
        return response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json");
    }

    @Nested
    class Health {

        @Test
        void healthReportsDynamoDbAndSnsUp() {
            HttpResponse<String> response = get("/health", null);

            assertEquals(200, response.statusCode());
            JsonNode health = json(response);
            assertEquals("UP", health.get("status").asText());
            assertEquals("identity-service", health.get("service").asText());
            assertEquals("UP", health.get("checks").get("dynamodb").asText());
            assertEquals("UP", health.get("checks").get("sns").asText());
        }

        @Test
        void healthStays200UpEvenWhenNonCriticalSnsCheckIsDown() {
            String missingTopic = TOPIC_ARN.replace("urbanmove-domain-events", "missing-health-topic");
            ServiceConfig degradedConfig = new ServiceConfig(
                    "identity-service",
                    0,
                    REGION,
                    ENDPOINT,
                    TABLE,
                    false,
                    missingTopic,
                    3600,
                    TEST_JWT_SECRET,
                    "classpath:seed/users.json",
                    null);

            try (IdentityApplication degradedApp = IdentityApplication.start(degradedConfig)) {
                HttpResponse<String> response = requestOnPort(
                        degradedApp.port(), "GET", "/health", null, null, null, null);

                assertEquals(200, response.statusCode());
                JsonNode health = json(response);
                assertEquals("UP", health.get("status").asText());
                assertEquals("UP", health.get("checks").get("dynamodb").asText());
                assertEquals("DOWN", health.get("checks").get("sns").asText());
            }
        }
    }

    @Nested
    class RegistrationAndIdempotency {

        @Test
        void registerReturns201WithLocationAndPublishesUserRegisteredWithCorrelationId() {
            String email = uniqueEmail("reg");
            String correlationId = UUID.randomUUID().toString();

            HttpResponse<String> response = request(
                    "POST",
                    "/auth/register",
                    null,
                    UUID.randomUUID().toString(),
                    correlationId,
                    Map.of("email", email, "password", "StrongPassword2026!", "fullName", "Laura Santana"));

            assertEquals(201, response.statusCode(), response.body());
            JsonNode user = json(response);
            String userId = user.get("userId").asText();
            assertEquals("/users/" + userId, response.headers().firstValue("Location").orElseThrow());
            assertEquals(correlationId, response.headers().firstValue("X-Correlation-Id").orElseThrow());
            assertEquals(email, user.get("email").asText());
            assertEquals("ACTIVE", user.get("status").asText());
            assertTrue(user.get("deletedAt").isNull());

            List<JsonNode> events = awaitEvents(userId, 1);
            JsonNode event = events.get(0);
            assertEquals("UserRegistered", event.get("eventType").asText());
            assertEquals("urbanmove.identity", event.get("source").asText());
            assertEquals(correlationId, event.get("correlationId").asText());
            assertEquals(userId, event.get("payload").get("userId").asText());
            assertEquals(email, event.get("payload").get("email").asText());
            assertEquals("Laura Santana", event.get("payload").get("fullName").asText());
            assertEquals("user", event.get("payload").get("role").asText());
        }

        @Test
        void idempotencyKeyReplayReturns200WithSingleEventAndReuseWithDifferentPayloadReturns409() {
            String email = uniqueEmail("idem");
            String key = UUID.randomUUID().toString();
            Map<String, Object> payload = Map.of(
                    "email", email, "password", "StrongPassword2026!", "fullName", "Idem User");

            HttpResponse<String> first = request("POST", "/auth/register", null, key, null, payload);
            HttpResponse<String> replay = request("POST", "/auth/register", null, key, null, payload);

            assertEquals(201, first.statusCode());
            assertEquals(200, replay.statusCode());
            String userId = json(first).get("userId").asText();
            assertEquals(userId, json(replay).get("userId").asText());

            awaitEvents(userId, 1);
            assertEquals(1, eventsSoFar(userId).size());

            HttpResponse<String> reused = request("POST", "/auth/register", null, key, null,
                    Map.of("email", uniqueEmail("other"), "password", "StrongPassword2026!", "fullName", "Other"));
            assertEquals(409, reused.statusCode());
            assertTrue(isProblemJson(reused));
            assertEquals("/problems/idempotency-key-reused", json(reused).get("type").asText());
        }

        @Test
        void concurrentRegistrationsWithSameEmailCreateExactlyOneAccount() throws Exception {
            String email = uniqueEmail("race-email");

            List<HttpResponse<String>> responses = inParallel(8, () -> registerUser(
                    email, "StrongPassword2026!", "Concurrent User"));

            long created = responses.stream().filter(r -> r.statusCode() == 201).count();
            long conflicts = responses.stream()
                    .filter(r -> r.statusCode() == 409
                            && "/problems/email-already-registered".equals(json(r).get("type").asText()))
                    .count();

            assertEquals(1, created, () -> statuses(responses));
            assertEquals(7, conflicts, () -> statuses(responses));
        }

        @Test
        void concurrentIdenticalRegistrationsWithSameIdempotencyKeySucceedOnceAndEmitOneEvent() throws Exception {
            String email = uniqueEmail("race-idem");
            String key = UUID.randomUUID().toString();
            Map<String, Object> body = Map.of(
                    "email", email, "password", "StrongPassword2026!", "fullName", "Concurrent Idem");

            List<HttpResponse<String>> responses = inParallel(8, () ->
                    request("POST", "/auth/register", null, key, null, body));

            assertEquals(1, responses.stream().filter(r -> r.statusCode() == 201).count(), () -> statuses(responses));
            assertEquals(7, responses.stream().filter(r -> r.statusCode() == 200).count(), () -> statuses(responses));
            List<String> userIds = responses.stream()
                    .map(r -> json(r).get("userId").asText())
                    .distinct()
                    .toList();
            assertEquals(1, userIds.size());
            awaitEvents(userIds.get(0), 1);
            assertEquals(1, eventsSoFar(userIds.get(0)).size());
        }

        @Test
        void registerWithInvalidOrExpiredAuthorizationHeaderReturns401() {
            Map<String, Object> body = Map.of(
                    "email", uniqueEmail("bad-hdr"), "password", "StrongPassword2026!", "fullName", "Bad Auth");

            HttpResponse<String> invalidHeader = requestOnPort(
                    APP.port(), "POST", "/auth/register", "Bearer not-a-jwt",
                    UUID.randomUUID().toString(), null, body);
            assertEquals(401, invalidHeader.statusCode());
            assertTrue(isProblemJson(invalidHeader));
            assertEquals("/problems/unauthorized", json(invalidHeader).get("type").asText());
            assertEquals("Invalid or expired Authorization header.", json(invalidHeader).get("detail").asText());

            String expired = token(List.of("user"), "usr-expired", Instant.now().minusSeconds(60));
            HttpResponse<String> expiredHeader = requestOnPort(
                    APP.port(), "POST", "/auth/register", "Bearer " + expired,
                    UUID.randomUUID().toString(), null, body);
            assertEquals(401, expiredHeader.statusCode());
            assertEquals("/problems/unauthorized", json(expiredHeader).get("type").asText());
            assertEquals("Invalid or expired Authorization header.", json(expiredHeader).get("detail").asText());

            HttpResponse<String> basicHeader = requestOnPort(
                    APP.port(), "POST", "/auth/register", "Basic dGVzdA==",
                    UUID.randomUUID().toString(), null, body);
            assertEquals(401, basicHeader.statusCode());
            assertEquals("/problems/unauthorized", json(basicHeader).get("type").asText());
            assertEquals("Invalid or expired Authorization header.", json(basicHeader).get("detail").asText());

            String validToken = token(List.of("user"), "usr-existing", Instant.now().plusSeconds(300));
            HttpResponse<String> withValidBearer = requestOnPort(
                    APP.port(), "POST", "/auth/register", "Bearer " + validToken,
                    UUID.randomUUID().toString(), null,
                    Map.of("email", uniqueEmail("valid-hdr"), "password", "StrongPassword2026!", "fullName", "Valid Auth"));
            assertEquals(201, withValidBearer.statusCode(), withValidBearer.body());
        }
    }

    @Nested
    class LoginAndAccountLifecycle {

        @Test
        void loginIssuesJwtAcceptedByZonesVerifierAndAntiEnumerationReturnsIdentical401() throws Exception {
            String email = uniqueEmail("login");
            String password = "StrongPassword2026!";
            HttpResponse<String> reg = registerUser(email, password, "Login User");
            assertEquals(201, reg.statusCode());
            String userId = json(reg).get("userId").asText();

            HttpResponse<String> login = loginUser(email, password);
            assertEquals(200, login.statusCode(), login.body());
            JsonNode loginBody = json(login);
            assertEquals("Bearer", loginBody.get("tokenType").asText());
            assertEquals(28_800, loginBody.get("expiresIn").asInt());
            String jwt = loginBody.get("accessToken").asText();

            // Verifica con la misma lógica exacta de JwtVerifier de services/zones.
            JWTClaimsSet verified = verifyWithZonesProcessor(jwt);
            assertEquals(userId, verified.getSubject());
            assertEquals(List.of("user"), verified.getStringListClaim("roles"));

            // Anti-enumeración: correo desconocido, contraseña errónea y cuenta DELETED -> misma respuesta 401.
            HttpResponse<String> unknownEmail = loginUser(uniqueEmail("missing"), password);
            HttpResponse<String> wrongPassword = loginUser(email, "WrongPassword2026!");

            assertEquals(204, delete("/auth/me", jwt).statusCode());
            HttpResponse<String> deletedAccount = loginUser(email, password);

            for (HttpResponse<String> resp : List.of(unknownEmail, wrongPassword, deletedAccount)) {
                assertEquals(401, resp.statusCode());
                assertTrue(isProblemJson(resp));
                JsonNode problem = json(resp);
                assertEquals("/problems/invalid-credentials", problem.get("type").asText());
                assertEquals("Invalid credentials", problem.get("title").asText());
                assertEquals("Invalid email or password.", problem.get("detail").asText());
            }
        }

        @Test
        void meAndSoftDeleteClearPiiPreserveDeletedAtAndAllowEmailReuse() {
            String email = uniqueEmail("delete-reuse");
            String password = "StrongPassword2026!";

            HttpResponse<String> reg1 = registerUser(email, password, "First Account");
            assertEquals(201, reg1.statusCode());
            String firstUserId = json(reg1).get("userId").asText();
            String jwt1 = json(loginUser(email, password)).get("accessToken").asText();

            // GET /auth/me activo -> 200 (incluyendo esquema 'bearer ' insensible a mayúsculas RFC 7235)
            HttpResponse<String> meActive = get("/auth/me", jwt1);
            assertEquals(200, meActive.statusCode());
            assertEquals(firstUserId, json(meActive).get("userId").asText());
            HttpResponse<String> meLowerBearer = requestOnPort(
                    APP.port(), "GET", "/auth/me", "bearer " + jwt1, null, null, null);
            assertEquals(200, meLowerBearer.statusCode());

            // Primer DELETE /auth/me -> 204
            HttpResponse<String> del1 = delete("/auth/me", jwt1);
            assertEquals(204, del1.statusCode());
            assertTrue(del1.body().isEmpty());

            // Consulta admin: DELETED, email: null, deletedAt presente
            JsonNode deletedView = json(get("/users/" + firstUserId, ADMIN));
            assertEquals("DELETED", deletedView.get("status").asText());
            assertTrue(deletedView.get("email").isNull());
            String originalDeletedAt = deletedView.get("deletedAt").asText();
            assertFalse(originalDeletedAt.isBlank());

            // Segundo DELETE /auth/me -> idempotente 204, preserva deletedAt
            HttpResponse<String> del2 = delete("/auth/me", jwt1);
            assertEquals(204, del2.statusCode());
            JsonNode deletedAgainView = json(get("/users/" + firstUserId, ADMIN));
            assertEquals(originalDeletedAt, deletedAgainView.get("deletedAt").asText());

            // GET /auth/me tras baja -> 401
            assertEquals(401, get("/auth/me", jwt1).statusCode());

            // Re-registro con el mismo email -> 201 con nuevo userId
            HttpResponse<String> reg2 = registerUser(email, "NewStrongPassword2026!", "Second Account");
            assertEquals(201, reg2.statusCode(), reg2.body());
            String secondUserId = json(reg2).get("userId").asText();
            assertNotEquals(firstUserId, secondUserId);

            // Login con el email reutilizado entra a la nueva cuenta
            HttpResponse<String> login2 = loginUser(email, "NewStrongPassword2026!");
            assertEquals(200, login2.statusCode());
            assertEquals(secondUserId, json(login2).get("user").get("userId").asText());
        }
    }

    @Nested
    class AdministrationAndSecurity {

        @Test
        void serviceTokensNonAdminsAndRolelessTokensAreRejectedWith403() {
            String serviceAdmin = token(List.of("admin"), "svc-relocation-engine", Instant.now().plusSeconds(300));
            String maintenanceUser = token("maintenance");
            String noOfficialRoles = token(List.of("guest"), "usr-guest", Instant.now().plusSeconds(300));

            for (String forbiddenToken : List.of(serviceAdmin, maintenanceUser, noOfficialRoles)) {
                assertEquals(403, get("/users", forbiddenToken).statusCode());
                assertEquals(403, get("/users/usr-demo-user", forbiddenToken).statusCode());
                assertEquals(403, put("/users/usr-demo-user/roles", forbiddenToken,
                        Map.of("roles", List.of("admin"))).statusCode());
            }

            // Token de servicio svc-* en rutas /users* devuelve 403 ANTES de validar path/query/body (400)
            assertEquals(403, get("/users/BAD-ID", serviceAdmin).statusCode());
            assertEquals(403, get("/users?limit=bad", serviceAdmin).statusCode());
            assertEquals(403, put("/users/BAD-ID/roles", serviceAdmin,
                    Map.of("roles", List.of("invalid"))).statusCode());

            // Token con sub inválido (ni usr-* ni svc-*) -> 401
            String badSub = token(List.of("admin"), "invalid-sub", Instant.now().plusSeconds(300));
            assertEquals(401, get("/users", badSub).statusCode());
        }

        @Test
        void listsWithFiltersAndCursorPaginationAndUpdatesRoles() throws Exception {
            String emailA = uniqueEmail("page-a");
            String emailB = uniqueEmail("page-b");
            String password = "StrongPassword2026!";

            String userA = json(registerUser(emailA, password, "User A")).get("userId").asText();
            String userB = json(registerUser(emailB, password, "User B")).get("userId").asText();

            // Actualiza roles de userA a [user, maintenance] y comprueba nuevo JWT
            HttpResponse<String> updated = put("/users/" + userA + "/roles", ADMIN,
                    Map.of("roles", List.of("user", "maintenance")));
            assertEquals(200, updated.statusCode(), updated.body());
            List<String> updatedRoles = new ArrayList<>();
            json(updated).get("roles").forEach(r -> updatedRoles.add(r.asText()));
            assertEquals(Set.of("user", "maintenance"), new HashSet<>(updatedRoles));

            String freshJwt = json(loginUser(emailA, password)).get("accessToken").asText();
            JWTClaimsSet claims = verifyWithZonesProcessor(freshJwt);
            assertEquals(Set.of("user", "maintenance"), new HashSet<>(claims.getStringListClaim("roles")));

            // Da de baja a userB para probar filtro status=DELETED y 409 en PUT /roles
            String jwtB = json(loginUser(emailB, password)).get("accessToken").asText();
            assertEquals(204, delete("/auth/me", jwtB).statusCode());

            HttpResponse<String> rolesOnDeleted = put("/users/" + userB + "/roles", ADMIN,
                    Map.of("roles", List.of("admin")));
            assertEquals(409, rolesOnDeleted.statusCode());
            JsonNode problem = json(rolesOnDeleted);
            assertEquals("/problems/invalid-state-transition", problem.get("type").asText());
            assertEquals("DELETED", problem.get("currentState").asText());
            assertEquals("UPDATE_ROLES", problem.get("action").asText());

            // Filtro role=maintenance&status=ACTIVE encuentra a userA y no a userB
            JsonNode maintenancePage = json(get("/users?role=maintenance&status=ACTIVE&limit=200", ADMIN));
            Set<String> maintenanceIds = collectIds(maintenancePage);
            assertTrue(maintenanceIds.contains(userA));
            assertFalse(maintenanceIds.contains(userB));

            // Filtro status=DELETED encuentra a userB
            JsonNode deletedPage = json(get("/users?status=DELETED&limit=200", ADMIN));
            assertTrue(collectIds(deletedPage).contains(userB));

            // Paginación completa con limit=1
            Set<String> paginatedIds = new HashSet<>();
            String cursor = null;
            int pages = 0;
            do {
                String url = "/users?limit=1" + (cursor == null ? "" : "&cursor=" + cursor);
                HttpResponse<String> resp = get(url, ADMIN);
                assertEquals(200, resp.statusCode(), resp.body());
                JsonNode page = json(resp);
                assertTrue(page.get("items").size() <= 1);
                paginatedIds.addAll(collectIds(page));
                cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
                pages++;
            } while (cursor != null && pages < 500);
            assertTrue(paginatedIds.contains(userA));
            assertTrue(paginatedIds.contains(userB));

            // Cursor manipulado -> 400 /problems/validation con errors[0].field == "cursor"
            HttpResponse<String> badCursor = get("/users?cursor=not-a-valid-cursor", ADMIN);
            assertEquals(400, badCursor.statusCode());
            assertTrue(isProblemJson(badCursor));
            assertEquals("/problems/validation", json(badCursor).get("type").asText());
            assertEquals("cursor", json(badCursor).get("errors").get(0).get("field").asText());
        }

        @Test
        void paginatesAcrossMixedActiveAndDeletedAccountsWithoutDuplicates() {
            String password = "StrongPassword2026!";
            String emailActive1 = uniqueEmail("mix-a1");
            String emailDeleted1 = uniqueEmail("mix-d1");
            String emailActive2 = uniqueEmail("mix-a2");
            String emailDeleted2 = uniqueEmail("mix-d2");

            String idA1 = json(registerUser(emailActive1, password, "Mix Active 1")).get("userId").asText();
            String idD1 = json(registerUser(emailDeleted1, password, "Mix Deleted 1")).get("userId").asText();
            String idA2 = json(registerUser(emailActive2, password, "Mix Active 2")).get("userId").asText();
            String idD2 = json(registerUser(emailDeleted2, password, "Mix Deleted 2")).get("userId").asText();

            String jwtD1 = json(loginUser(emailDeleted1, password)).get("accessToken").asText();
            String jwtD2 = json(loginUser(emailDeleted2, password)).get("accessToken").asText();
            assertEquals(204, delete("/auth/me", jwtD1).statusCode());
            assertEquals(204, delete("/auth/me", jwtD2).statusCode());

            List<String> traversed = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                String url = "/users?limit=2" + (cursor == null ? "" : "&cursor=" + cursor);
                HttpResponse<String> resp = get(url, ADMIN);
                assertEquals(200, resp.statusCode(), resp.body());
                JsonNode page = json(resp);
                assertTrue(page.get("items").size() <= 2);
                page.get("items").forEach(item -> traversed.add(item.get("userId").asText()));
                cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
                pages++;
            } while (cursor != null && pages < 500);

            assertEquals(null, cursor, "la última página debe terminar con nextCursor null");
            assertEquals(traversed.size(), new HashSet<>(traversed).size(), "no debe haber duplicados entre páginas");
            assertTrue(traversed.containsAll(List.of(idA1, idD1, idA2, idD2)), traversed.toString());
        }

        @Test
        void paginatesWithRoleFilterAcrossSmallPages() {
            String password = "StrongPassword2026!";
            List<String> expectedMaintenance = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                String email = uniqueEmail("mnt-page-" + i);
                String userId = json(registerUser(email, password, "Maint User " + i)).get("userId").asText();
                HttpResponse<String> updated = put("/users/" + userId + "/roles", ADMIN,
                        Map.of("roles", List.of("user", "maintenance")));
                assertEquals(200, updated.statusCode(), updated.body());
                expectedMaintenance.add(userId);
                // Intercala usuarios sin rol maintenance para ejercitar FilterExpression tras Limit en DynamoDB.
                registerUser(uniqueEmail("plain-page-" + i), password, "Plain User " + i);
            }

            List<String> seen = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                String url = "/users?role=maintenance&limit=1" + (cursor == null ? "" : "&cursor=" + cursor);
                HttpResponse<String> resp = get(url, ADMIN);
                assertEquals(200, resp.statusCode(), resp.body());
                JsonNode page = json(resp);
                assertTrue(page.get("items").size() <= 1);
                page.get("items").forEach(item -> seen.add(item.get("userId").asText()));
                cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
                pages++;
            } while (cursor != null && pages < 500);

            assertEquals(null, cursor);
            assertEquals(seen.size(), new HashSet<>(seen).size(), "no debe haber duplicados con filtro role");
            assertTrue(seen.containsAll(expectedMaintenance), seen.toString());
        }
    }

    @Test
    void anEventThatCouldNotBePublishedIsRelayedLater() {
        String email = uniqueEmail("outbox-recover");
        String userId = "usr-outbox-" + UUID.randomUUID().toString().substring(0, 8);
        SdkHttpClient http = AwsClients.httpClient();
        try (DynamoDbClient dynamo = AwsClients.dynamoDb(CONFIG.awsRegion(), CONFIG.endpoint(), http);
             SnsClient sns = AwsClients.sns(CONFIG.awsRegion(), CONFIG.endpoint(), http)) {
            DynamoUserReader reader = new DynamoUserReader(dynamo, TABLE);
            DynamoUserRegistrationWriter writer = new DynamoUserRegistrationWriter(
                    dynamo, new TransactionItems(TABLE, new EventEnvelopes(JSON), Clock.systemUTC()));
            DynamoIdempotencyStore idempotency = new DynamoIdempotencyStore(dynamo, TABLE);
            String missingTopic = TOPIC_ARN.replace("urbanmove-domain-events", "topic-that-does-not-exist");
            SnsOutboxPublisher brokenBus = new SnsOutboxPublisher(dynamo, sns, TABLE, missingTopic);

            RegisterUserUseCase withBrokenBus = new RegisterUserUseCase(
                    reader,
                    writer,
                    idempotency,
                    new Pbkdf2PasswordHasher(),
                    brokenBus,
                    () -> new UserId(userId),
                    UUID::randomUUID,
                    Clock.systemUTC());

            RegisterUser.Result result = withBrokenBus.execute(new RegisterUser.Command(
                    new EmailAddress(email),
                    new NewPassword("StrongPassword2026!"),
                    new FullName("Outbox Recovery"),
                    UUID.randomUUID(),
                    UUID.randomUUID()));

            assertTrue(result instanceof RegisterUser.Result.Created, "la cuenta se persiste aunque SNS falle");
            assertEquals(0, brokenBus.relayPending(), "con el bus caído no se publica nada");
            assertTrue(eventsSoFar(userId).isEmpty(), "el evento sigue pendiente en el outbox");
        } finally {
            http.close();
        }

        assertTrue(APP.relayPendingEvents() >= 1, "cuando el bus vuelve, el relé publica el evento pendiente");

        List<JsonNode> events = awaitEvents(userId, 1);
        assertEquals("UserRegistered", events.get(0).get("eventType").asText());
        assertEquals(email, events.get(0).get("payload").get("email").asText());
    }

    @Nested
    class Seeding {

        @Test
        void seedsDemoUsersIdempotentlyWhenPasswordConfiguredAndSkipsWhenAbsent() {
            String seedTable = "urbanmove-identity-seed-" + UUID.randomUUID().toString().substring(0, 8);
            String seedPassword = "DemoSeedPassword2026!";

            ServiceConfig withSeed = new ServiceConfig(
                    "identity-service",
                    0,
                    REGION,
                    ENDPOINT,
                    seedTable,
                    true,
                    TOPIC_ARN,
                    3600,
                    TEST_JWT_SECRET,
                    "classpath:seed/users.json",
                    seedPassword);

            int beforeUser = eventsSoFar("usr-demo-user").size();
            int beforeTech = eventsSoFar("usr-demo-tech").size();
            int beforeAdmin = eventsSoFar("usr-demo-admin").size();

            try (IdentityApplication seededApp = IdentityApplication.start(withSeed)) {
                HttpResponse<String> loginUser = requestOnPort(seededApp.port(), "POST", "/auth/login",
                        null, null, null, Map.of("email", "user@urbanmove.com", "password", seedPassword));
                HttpResponse<String> loginTech = requestOnPort(seededApp.port(), "POST", "/auth/login",
                        null, null, null, Map.of("email", "tech@urbanmove.com", "password", seedPassword));
                HttpResponse<String> loginAdmin = requestOnPort(seededApp.port(), "POST", "/auth/login",
                        null, null, null, Map.of("email", "admin@urbanmove.com", "password", seedPassword));

                assertEquals(200, loginUser.statusCode(), loginUser.body());
                assertEquals(200, loginTech.statusCode(), loginTech.body());
                assertEquals(200, loginAdmin.statusCode(), loginAdmin.body());
                assertEquals("usr-demo-user", json(loginUser).get("user").get("userId").asText());
                assertEquals("usr-demo-tech", json(loginTech).get("user").get("userId").asText());
                assertEquals("usr-demo-admin", json(loginAdmin).get("user").get("userId").asText());

                assertEquals("user", awaitEvents("usr-demo-user", beforeUser + 1).get(beforeUser).get("payload").get("role").asText());
                assertEquals("maintenance", awaitEvents("usr-demo-tech", beforeTech + 1).get(beforeTech).get("payload").get("role").asText());
                assertEquals("admin", awaitEvents("usr-demo-admin", beforeAdmin + 1).get(beforeAdmin).get("payload").get("role").asText());
            }

            // Segundo arranque sobre la misma tabla: idempotente, sin duplicar eventos.
            try (IdentityApplication restartedApp = IdentityApplication.start(withSeed)) {
                HttpResponse<String> list = requestOnPort(
                        restartedApp.port(), "GET", "/users", "Bearer " + ADMIN, null, null, null);
                assertEquals(200, list.statusCode());
                assertEquals(3, json(list).get("items").size());
                assertEquals(beforeUser + 1, eventsSoFar("usr-demo-user").size());
                assertEquals(beforeTech + 1, eventsSoFar("usr-demo-tech").size());
                assertEquals(beforeAdmin + 1, eventsSoFar("usr-demo-admin").size());
            }

            // Sin SEED_USERS_PASSWORD: omite la siembra limpiamente.
            String noSeedTable = "urbanmove-identity-noseed-" + UUID.randomUUID().toString().substring(0, 8);
            ServiceConfig withoutSeed = new ServiceConfig(
                    "identity-service",
                    0,
                    REGION,
                    ENDPOINT,
                    noSeedTable,
                    true,
                    TOPIC_ARN,
                    3600,
                    TEST_JWT_SECRET,
                    "classpath:seed/users.json",
                    null);
            try (IdentityApplication noSeedApp = IdentityApplication.start(withoutSeed)) {
                HttpResponse<String> list = requestOnPort(
                        noSeedApp.port(), "GET", "/users", "Bearer " + ADMIN, null, null, null);
                assertEquals(200, list.statusCode());
                assertEquals(0, json(list).get("items").size());
            }
        }
    }

    @Nested
    class LastAdminProtection {

        @Test
        void preventsDemotingOrDeletingLastAdminAndProtectsConcurrentMutualDemotion() throws Exception {
            String table = "urbanmove-identity-last-admin-it-" + UUID.randomUUID().toString().substring(0, 8);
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

                // 1) No se puede retirar admin al único administrador activo
                HttpResponse<String> demoteSolo = requestOnPort(port, "PUT", "/users/usr-demo-admin/roles",
                        "Bearer " + adminJwt, null, null, Map.of("roles", List.of("user")));
                assertEquals(409, demoteSolo.statusCode(), demoteSolo.body());
                assertEquals("/problems/last-admin", json(demoteSolo).get("type").asText());

                // 2) Tampoco puede darse de baja a sí mismo si es el último admin activo
                assertEquals(200, requestOnPort(port, "PUT", "/users/usr-demo-admin/roles",
                        "Bearer " + adminJwt, null, null, Map.of("roles", List.of("user", "admin"))).statusCode());
                String dualAdminJwt = json(requestOnPort(port, "POST", "/auth/login", null, null, null,
                        Map.of("email", "admin@urbanmove.com", "password", seedPassword)))
                        .get("accessToken").asText();
                HttpResponse<String> deleteSolo = requestOnPort(
                        port, "DELETE", "/auth/me", "Bearer " + dualAdminJwt, null, null, null);
                assertEquals(409, deleteSolo.statusCode(), deleteSolo.body());
                assertEquals("/problems/last-admin", json(deleteSolo).get("type").asText());

                // 3) Promocionar un segundo admin (usr-demo-user) -> ahora hay 2 admins activos
                assertEquals(200, requestOnPort(port, "PUT", "/users/usr-demo-user/roles",
                        "Bearer " + dualAdminJwt, null, null, Map.of("roles", List.of("user", "admin"))).statusCode());
                String secondAdminJwt = json(requestOnPort(port, "POST", "/auth/login", null, null, null,
                        Map.of("email", "user@urbanmove.com", "password", seedPassword)))
                        .get("accessToken").asText();

                // 4) Degradación mutua concurrente: exactamente 1 tiene éxito (200) y el otro recibe 409 /problems/last-admin
                ExecutorService pool = Executors.newFixedThreadPool(2);
                try {
                    Future<HttpResponse<String>> f1 = pool.submit(() -> requestOnPort(
                            port, "PUT", "/users/usr-demo-user/roles",
                            "Bearer " + dualAdminJwt, null, null, Map.of("roles", List.of("user"))));
                    Future<HttpResponse<String>> f2 = pool.submit(() -> requestOnPort(
                            port, "PUT", "/users/usr-demo-admin/roles",
                            "Bearer " + secondAdminJwt, null, null, Map.of("roles", List.of("user"))));
                    List<HttpResponse<String>> results = List.of(f1.get(), f2.get());

                    assertEquals(1, results.stream().filter(r -> r.statusCode() == 200).count(),
                            () -> statuses(results));
                    assertEquals(1, results.stream()
                                    .filter(r -> r.statusCode() == 409
                                            && "/problems/last-admin".equals(json(r).get("type").asText()))
                                    .count(),
                            () -> statuses(results));
                } finally {
                    pool.shutdownNow();
                }

                // Comprobar que queda exactamente 1 administrador humano activo
                JsonNode activeAdmins = json(requestOnPort(
                        port, "GET", "/users?role=admin&status=ACTIVE", "Bearer " + ADMIN, null, null, null));
                assertEquals(1, activeAdmins.get("items").size(), activeAdmins.toString());
            }
        }
    }

    private static JWTClaimsSet verifyWithZonesProcessor(String token) throws Exception {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        byte[] key = TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8);
        processor.setJWSKeySelector(
                new SingleKeyJWSKeySelector<>(JWSAlgorithm.HS256, new SecretKeySpec(key, "HmacSHA256")));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(null, Set.of("sub", "exp")));
        return processor.process(token, null);
    }

    private static Set<String> collectIds(JsonNode page) {
        Set<String> ids = new HashSet<>();
        page.get("items").forEach(item -> ids.add(item.get("userId").asText()));
        return ids;
    }

    private static String statuses(List<HttpResponse<String>> responses) {
        return responses.stream().map(r -> r.statusCode() + " " + r.body()).toList().toString();
    }

    private static List<HttpResponse<String>> inParallel(int times, Callable<HttpResponse<String>> call)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(times);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                futures.add(pool.submit(call));
            }
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                responses.add(future.get());
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }
}
