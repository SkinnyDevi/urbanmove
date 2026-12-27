package com.urbanmove.profiles.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.profiles.architecture.ports.in.profile.DeleteMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetProfileByUserId;
import com.urbanmove.profiles.architecture.ports.in.profile.UpdateMyProfile;
import com.urbanmove.profiles.infrastructure.http.RequestContext;
import com.urbanmove.profiles.infrastructure.http.RequestContextHolder;
import com.urbanmove.profiles.infrastructure.logging.JsonLogEncoder;
import io.javalin.Javalin;
import io.javalin.http.HttpStatus;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Tests HTTP unitarios (sin Docker) de ProfilesHttpApi: limpieza de RequestContextHolder, beforeMatched y UUID canónico. */
final class ProfilesHttpApiTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    @Test
    void clearsRequestContextHolderAndMdcAfter400ValidationError() throws Exception {
        RequestContextHolder holder = new RequestContextHolder();
        AtomicReference<RequestContext> observedAfterError = new AtomicReference<>(
                new RequestContext("sentinel", "sentinel"));
        AtomicReference<String> observedMdcAfterError = new AtomicReference<>("sentinel");
        CountDownLatch afterRan = new CountDownLatch(1);

        Javalin app = buildApp(holder);
        app.unsafe.routes.after(ctx -> {
            observedAfterError.set(holder.get());
            observedMdcAfterError.set(MDC.get(JsonLogEncoder.CORRELATION_ID));
            afterRan.countDown();
        });
        app.start(0);
        try {
            String userJwt = sign("usr-0007", List.of("user"));
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/profiles/me"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + userJwt)
                    .header("X-Correlation-Id", "11111111-1111-4111-8111-111111111111")
                    .header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"version\":0,\"unknown\":true}"))
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(400, response.statusCode());
            assertTrue(afterRan.await(2, TimeUnit.SECONDS), "after hook did not run");
            assertNull(observedAfterError.get(), "RequestContextHolder must be cleared after 400 response");
            assertNull(observedMdcAfterError.get(), "MDC correlationId must be cleared after 400 response");
        } finally {
            app.stop();
        }
    }

    @Test
    void rejectsServiceCallerWith403InBeforeMatchedBeforePathOrBodyValidation() throws Exception {
        RequestContextHolder holder = new RequestContextHolder();
        Javalin app = buildApp(holder);
        app.start(0);
        try {
            String svcAdminJwt = sign("svc-test", List.of("admin"));
            HttpRequest badPath = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/profiles/BAD-ID"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + svcAdminJwt)
                    .GET()
                    .build();
            HttpResponse<String> badPathResponse = HTTP.send(badPath, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, badPathResponse.statusCode());
            assertEquals("/problems/forbidden", JSON.readTree(badPathResponse.body()).get("type").asText());

            String svcUserJwt = sign("svc-test", List.of("user", "admin"));
            HttpRequest badBody = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/profiles/me"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + svcUserJwt)
                    .header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("{not-valid-json"))
                    .build();
            HttpResponse<String> badBodyResponse = HTTP.send(badBody, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, badBodyResponse.statusCode());
            assertEquals("/problems/forbidden", JSON.readTree(badBodyResponse.body()).get("type").asText());
        } finally {
            app.stop();
        }
    }

    @Test
    void replacesNonCanonicalCorrelationIdHeaderWithCanonicalUuid() throws Exception {
        RequestContextHolder holder = new RequestContextHolder();
        Javalin app = buildApp(holder);
        app.start(0);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/health"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-Correlation-Id", "1-2-3-4-5")
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            String returned = response.headers().firstValue("X-Correlation-Id").orElse("");
            assertNotEquals("1-2-3-4-5", returned);
            assertTrue(CANONICAL_UUID.matcher(returned).matches(), "Expected canonical UUID but got: " + returned);
        } finally {
            app.stop();
        }
    }

    private static Javalin buildApp(RequestContextHolder holder) {
        ProfileHandlers handlers = new ProfileHandlers(
                query -> new GetMyProfile.Result.NotFound(),
                command -> new UpdateMyProfile.Result.NotFound(),
                command -> new DeleteMyProfile.Result.AlreadyDeleted(),
                query -> new GetProfileByUserId.Result.NotFound(),
                new RequestParser(JSON));
        return ProfilesHttpApi.create(
                JSON,
                new TokenVerifier(SECRET),
                ctx -> ctx.status(HttpStatus.OK).json(java.util.Map.of("status", "UP", "service", "profiles-service")),
                holder,
                handlers);
    }

    private static String sign(String subject, List<String> roles) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .claim("roles", roles)
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(SECRET.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}
