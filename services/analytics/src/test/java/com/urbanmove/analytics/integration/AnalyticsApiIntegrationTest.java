package com.urbanmove.analytics.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;
import com.urbanmove.analytics.architecture.model.demand.BalanceStatus;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.maintenance.CompletedByWork;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.WithdrawalsByReason;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.infrastructure.aws.AwsClients;
import com.urbanmove.analytics.infrastructure.config.AnalyticsApplication;
import com.urbanmove.analytics.infrastructure.config.ServiceConfig;
import com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Integración E2E del servicio analytics completo contra DynamoDB en LocalStack. */
final class AnalyticsApiIntegrationTest {

    private static final String TABLE = "urbanmove-analytics";
    private static final String REGION = "us-east-1";
    private static final String SECRET = "integration-test-secret-with-at-least-32-bytes!!";
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final PeriodId DAY = new PeriodId("2026-11-09");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private static GenericContainer<?> localstack;
    private static SdkHttpClient awsHttp;
    private static DynamoDbClient dynamo;
    private static AnalyticsApplication app;
    private static String baseUrl;

    @BeforeAll
    static void startServiceAgainstLocalStack() {
        Assumptions.assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker no disponible; se omite test de integración con LocalStack");

        localstack = new GenericContainer<>("localstack/localstack:4.14.0")
                .withEnv("SERVICES", "dynamodb")
                .withExposedPorts(4566)
                .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));
        localstack.start();

        URI endpoint = URI.create("http://" + localstack.getHost() + ":" + localstack.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");

        ServiceConfig config = new ServiceConfig(
                "analytics-service",
                0,
                REGION,
                endpoint.toString(),
                TABLE,
                true,
                SECRET);
        app = AnalyticsApplication.start(config);
        baseUrl = "http://127.0.0.1:" + app.port();

        awsHttp = AwsClients.httpClient();
        dynamo = AwsClients.dynamoDb(REGION, Optional.of(endpoint.toString()), awsHttp);
        seedAnalyticsTable();
    }

    @AfterAll
    static void stopServiceAndLocalStack() {
        if (app != null) {
            app.close();
        }
        if (dynamo != null) {
            dynamo.close();
        }
        if (awsHttp != null) {
            awsHttp.close();
        }
        if (localstack != null) {
            localstack.stop();
        }
    }

    @Test
    void healthEndpointIsPublicAndReportsDynamoDbUp() throws Exception {
        HttpResponse<String> response = get("/health", null, null);
        assertEquals(200, response.statusCode());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("UP", body.get("status").asText());
        assertEquals("analytics-service", body.get("service").asText());
        assertEquals("UP", body.get("checks").get("dynamodb").asText());
    }

    @Test
    void allNineEndpointsServeSeededDataAndEchoCorrelationId() throws Exception {
        String adminJwt = sign("usr-admin-1", List.of("admin"));
        List<String> paths = List.of(
                "/health",
                "/analytics/summary?periodType=DAY",
                "/analytics/datamarts/users?periodType=DAY&limit=10",
                "/analytics/datamarts/reservations?periodType=DAY",
                "/analytics/datamarts/rides?periodType=DAY",
                "/analytics/datamarts/fleet",
                "/analytics/datamarts/maintenance?periodType=DAY",
                "/analytics/datamarts/operations?periodType=DAY",
                "/analytics/datamarts/demand?grain=ZONE_HOUR_TYPE&onlyHotspots=true");

        for (String path : paths) {
            String corrId = UUID.randomUUID().toString();
            HttpResponse<String> response = get(path, adminJwt, corrId);
            assertEquals(200, response.statusCode(), "Expected 200 on " + path + ": " + response.body());
            assertEquals(corrId, response.headers().firstValue("X-Correlation-Id").orElse(null));
        }

        JsonNode summary = JSON.readTree(get("/analytics/summary?periodType=DAY", adminJwt, null).body());
        assertEquals(12, summary.get("fleet").get("totalVehicles").asInt());
        assertEquals(1, summary.get("demand").get("activeHotspotsCount").asInt());

        JsonNode fleet = JSON.readTree(get("/analytics/datamarts/fleet", adminJwt, null).body());
        assertEquals(2, fleet.get("items").size());

        JsonNode demand = JSON.readTree(get("/analytics/datamarts/demand?grain=ZONE_HOUR&onlyHotspots=true", adminJwt, null).body());
        assertEquals(1, demand.get("items").size());
        assertTrue(demand.get("items").get(0).get("hotspot").asBoolean());

        JsonNode rangedDemand = JSON.readTree(get(
                "/analytics/datamarts/demand?grain=ZONE_HOUR_TYPE&from=2026-11-09T08:00:00Z&to=2026-11-09T09:00:00Z&onlyHotspots=true",
                adminJwt,
                null).body());
        assertEquals(1, rangedDemand.get("items").size());
        assertEquals("BIKE", rangedDemand.get("items").get(0).get("vehicleType").asText());
    }

    @Test
    void enforcesRoleMatrixAndAuthenticationAcrossEndpoints() throws Exception {
        String userJwt = sign("usr-user-1", List.of("user"));
        String maintJwt = sign("usr-maint-1", List.of("maintenance"));
        String adminJwt = sign("usr-admin-1", List.of("admin"));

        List<String> operationalEndpoints = List.of(
                "/analytics/summary",
                "/analytics/datamarts/reservations",
                "/analytics/datamarts/rides",
                "/analytics/datamarts/fleet",
                "/analytics/datamarts/maintenance",
                "/analytics/datamarts/operations",
                "/analytics/datamarts/demand");

        for (String path : operationalEndpoints) {
            assertEquals(401, get(path, null, null).statusCode(), path);
            assertEquals(403, get(path, userJwt, null).statusCode(), path);
            assertEquals(200, get(path, maintJwt, null).statusCode(), path);
            assertEquals(200, get(path, adminJwt, null).statusCode(), path);
        }

        assertEquals(401, get("/analytics/datamarts/users", null, null).statusCode());
        assertEquals(403, get("/analytics/datamarts/users", userJwt, null).statusCode());
        assertEquals(403, get("/analytics/datamarts/users", maintJwt, null).statusCode());
        assertEquals(200, get("/analytics/datamarts/users", adminJwt, null).statusCode());
    }

    @Test
    void usersEndpointSupportsSortedCursorPagination() throws Exception {
        String adminJwt = sign("usr-admin-1", List.of("admin"));
        List<String> collectedUserIds = new ArrayList<>();
        List<Integer> collectedRides = new ArrayList<>();
        String cursor = null;

        for (int page = 0; page < 3; page++) {
            String path = "/analytics/datamarts/users?periodType=DAY&period=2026-11-09&sortBy=ridesCount&limit=2"
                    + (cursor != null ? "&cursor=" + cursor : "");
            HttpResponse<String> response = get(path, adminJwt, null);
            assertEquals(200, response.statusCode());
            JsonNode body = JSON.readTree(response.body());
            for (JsonNode item : body.get("items")) {
                collectedUserIds.add(item.get("userId").asText());
                collectedRides.add(item.get("ridesCount").asInt());
            }
            JsonNode nextCursorNode = body.get("nextCursor");
            cursor = (nextCursorNode == null || nextCursorNode.isNull()) ? null : nextCursorNode.asText();
            if (page < 2) {
                assertFalse(cursor == null || cursor.isBlank(), "Expected nextCursor on page " + page);
            } else {
                assertEquals(null, cursor);
            }
        }

        assertEquals(List.of("usr-5", "usr-4", "usr-3", "usr-2", "usr-1"), collectedUserIds);
        assertEquals(List.of(10, 8, 6, 4, 2), collectedRides);
    }

    private static void seedAnalyticsTable() {
        ZoneId centro = new ZoneId("zone-centro");
        ZoneId norte = new ZoneId("zone-norte");

        put(AnalyticsItems.latestPeriodItem(PeriodType.DAY, DAY));
        put(AnalyticsItems.toItem(new AnalyticsSummary(
                PeriodType.DAY,
                DAY,
                NOW,
                new AnalyticsSummary.FleetSummary(12, 7, 1, 2, 1, 0, 1),
                new AnalyticsSummary.UsersSummary(5, 5),
                new AnalyticsSummary.ReservationsSummary(10, 2, 1, 0.2, 0.3),
                new AnalyticsSummary.RidesSummary(30, 12.0, 2.5, 75.0),
                new AnalyticsSummary.MaintenanceSummary(1, 0, 2, 1.0),
                new AnalyticsSummary.OperationsSummary(2, 2, 0, 30.0),
                new AnalyticsSummary.DemandSummary(1, 15))));

        put(AnalyticsItems.toSummaryItem(PeriodType.DAY, DAY, new UsersSummary(5, 5, 30, 3, 2), NOW));
        for (int i = 1; i <= 5; i++) {
            put(AnalyticsItems.toItem(
                    PeriodType.DAY,
                    DAY,
                    new UserMetrics(
                            new UserId("usr-" + i),
                            Role.USER,
                            i,
                            1,
                            0,
                            i * 2,
                            i * 600L,
                            i * 2.5,
                            i * 4.0,
                            true,
                            NOW),
                    NOW));
        }

        put(AnalyticsItems.toItem(
                PeriodType.DAY,
                DAY,
                new ReservationMetrics(centro, VehicleType.BIKE, 10, 7, 1, 2, 3, 0.2, 0.1, 0.3, 0.7, 120.0),
                NOW));
        put(AnalyticsItems.toItem(
                PeriodType.DAY,
                DAY,
                new RideMetrics(
                        centro, norte, VehicleType.BIKE, new TimeSlotLabel("06-10"),
                        12, 7200L, 600.0, 10.0, 24.0, 2.0, 30.0, 2.5),
                NOW));
        put(AnalyticsItems.toItem(
                new FleetStateBreakdown(centro, VehicleType.BIKE, 7, 1, 2, 1, 0, 0, 0, 0, 0, 11, 11),
                NOW,
                NOW));
        put(AnalyticsItems.toItem(
                new FleetStateBreakdown(ZoneRef.NONE, VehicleType.SCOOTER, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0),
                NOW,
                NOW));
        put(AnalyticsItems.toItem(
                PeriodType.DAY,
                DAY,
                new MaintenanceMetrics(
                        centro, VehicleType.BIKE, 2, 1, 0,
                        new WithdrawalsByReason(1, 0, 0, 0, 0),
                        2,
                        new CompletedByWork(2, 0, 0),
                        7200L, 3600.0, 1.0),
                NOW));
        put(AnalyticsItems.toItem(
                PeriodType.DAY,
                DAY,
                new OperationsMetrics(
                        norte, centro, VehicleType.BIKE, RelocationStrategy.THRESHOLD_RULE,
                        2, 2, 0, 1.0, 4, 4, 1800L, 900.0, 60L, 30.0, 1, 0.5),
                NOW));

        InstantRange h08 = new InstantRange(
                Instant.parse("2026-11-09T08:00:00Z"),
                Instant.parse("2026-11-09T09:00:00Z"));
        put(AnalyticsItems.toItem(new DemandSlot(
                h08, centro, VehicleType.BIKE, 1, 14, 10, 4, true, BalanceStatus.DEFICIT, 2, 0), NOW));
        put(AnalyticsItems.toItem(new DemandSlot(
                h08, centro, null, 2, 15, 11, 4, true, BalanceStatus.DEFICIT, 1, 0), NOW));
    }

    private static void put(Map<String, AttributeValue> item) {
        dynamo.putItem(r -> r.tableName(TABLE).item(item));
    }

    private static HttpResponse<String> get(String path, String bearer, String correlationId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(3))
                .GET();
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        if (correlationId != null) {
            builder.header("X-Correlation-Id", correlationId);
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String sign(String sub, List<String> roles) throws Exception {
        Instant issued = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(sub)
                .claim("roles", roles)
                .issueTime(Date.from(issued))
                .expirationTime(Date.from(issued.plusSeconds(3600)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(SECRET.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}
