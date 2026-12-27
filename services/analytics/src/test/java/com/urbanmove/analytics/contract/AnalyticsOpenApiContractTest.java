package com.urbanmove.analytics.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.demand.DemandThresholds;
import com.urbanmove.analytics.architecture.model.demand.DemandView;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;
import com.urbanmove.analytics.architecture.model.maintenance.CompletedByWork;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;
import com.urbanmove.analytics.architecture.model.maintenance.WithdrawalsByReason;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.rides.RidesView;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersPage;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.architecture.ports.out.Lookup;
import com.urbanmove.analytics.architecture.usecases.demand.GetDemandDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.fleet.GetFleetDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.maintenance.GetMaintenanceDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.operations.GetOperationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.reservations.GetReservationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.rides.GetRidesDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.summary.GetAnalyticsSummaryUseCase;
import com.urbanmove.analytics.architecture.usecases.users.GetUsersDataMartUseCase;
import com.urbanmove.analytics.infrastructure.health.HealthCheck;
import com.urbanmove.analytics.infrastructure.health.HealthCheckHandler;
import com.urbanmove.analytics.infrastructure.health.ProbeResult;
import com.urbanmove.analytics.infrastructure.in.http.AnalyticsHandlers;
import com.urbanmove.analytics.infrastructure.in.http.AnalyticsHttpApi;
import com.urbanmove.analytics.infrastructure.in.http.RequestParser;
import com.urbanmove.analytics.infrastructure.in.http.TokenVerifier;
import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests de contrato OpenAPI 3.1 contra `docs/contracts/openapi/analytics.yaml`. */
final class AnalyticsOpenApiContractTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Test
    void allAnalyticsEndpointsMatchOpenApi31Contract() throws Exception {
        Javalin app = startStubApp(true);
        try {
            String userJwt = sign("usr-user-1", List.of("user"));
            String maintJwt = sign("usr-maint-1", List.of("maintenance"));
            String adminJwt = sign("usr-admin-1", List.of("admin"));

            // /health 200
            HttpResponse<String> health = get(app, "/health", null);
            assertEquals(200, health.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/health", health);

            // /analytics/summary 200, 400, 401, 403
            HttpResponse<String> summary200 = get(app, "/analytics/summary?periodType=DAY&period=2026-11-09", maintJwt);
            assertEquals(200, summary200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/summary", summary200);

            HttpResponse<String> summary400 = get(app, "/analytics/summary?periodType=BAD", maintJwt);
            assertEquals(400, summary400.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/summary", summary400);

            HttpResponse<String> summary401 = get(app, "/analytics/summary", null);
            assertEquals(401, summary401.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/summary", summary401);

            HttpResponse<String> summary403 = get(app, "/analytics/summary", userJwt);
            assertEquals(403, summary403.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/summary", summary403);

            // /analytics/datamarts/users 200 (admin), 403 (maintenance)
            HttpResponse<String> users200 = get(app, "/analytics/datamarts/users?limit=10", adminJwt);
            assertEquals(200, users200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/users", users200);

            HttpResponse<String> users403 = get(app, "/analytics/datamarts/users", maintJwt);
            assertEquals(403, users403.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/users", users403);

            // /analytics/datamarts/reservations 200
            HttpResponse<String> res200 = get(app, "/analytics/datamarts/reservations", maintJwt);
            assertEquals(200, res200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/reservations", res200);

            // /analytics/datamarts/rides 200
            HttpResponse<String> rides200 = get(app, "/analytics/datamarts/rides", maintJwt);
            assertEquals(200, rides200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/rides", rides200);

            // /analytics/datamarts/fleet 200 (includes ZoneRef.NONE -> null zoneId)
            HttpResponse<String> fleet200 = get(app, "/analytics/datamarts/fleet", maintJwt);
            assertEquals(200, fleet200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/fleet", fleet200);

            // /analytics/datamarts/maintenance 200
            HttpResponse<String> maint200 = get(app, "/analytics/datamarts/maintenance", maintJwt);
            assertEquals(200, maint200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/maintenance", maint200);

            // /analytics/datamarts/operations 200
            HttpResponse<String> ops200 = get(app, "/analytics/datamarts/operations", maintJwt);
            assertEquals(200, ops200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/operations", ops200);

            // /analytics/datamarts/demand 200 (both ZONE_HOUR_TYPE and ZONE_HOUR rollup with null vehicleType)
            HttpResponse<String> demandType200 = get(app, "/analytics/datamarts/demand?grain=ZONE_HOUR_TYPE", maintJwt);
            assertEquals(200, demandType200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/demand", demandType200);

            HttpResponse<String> demandHour200 = get(app, "/analytics/datamarts/demand?grain=ZONE_HOUR", maintJwt);
            assertEquals(200, demandHour200.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/analytics/datamarts/demand", demandHour200);

            // Negative schema check: additionalProperties=false must reject unexpected fields
            assertFalse(Contracts.validateBody("GET", "/analytics/summary", 200, "{\"unexpected\":true}").isEmpty());
        } finally {
            app.stop();
        }
    }

    @Test
    void allSevenDataMartEndpointsMatch400And401And403OpenApiContracts() throws Exception {
        Javalin app = startStubApp(true);
        try {
            String userJwt = sign("usr-user-1", List.of("user"));
            String maintJwt = sign("usr-maint-1", List.of("maintenance"));
            String adminJwt = sign("usr-admin-1", List.of("admin"));

            assertErrorContracts(app, "/analytics/datamarts/users", "limit=999", adminJwt, maintJwt);
            assertErrorContracts(app, "/analytics/datamarts/users", "limit=999", adminJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/reservations", "periodType=BAD", maintJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/rides", "periodType=BAD", maintJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/fleet", "vehicleType=BAD", maintJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/maintenance", "periodType=BAD", maintJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/operations", "periodType=BAD", maintJwt, userJwt);
            assertErrorContracts(app, "/analytics/datamarts/demand", "grain=BAD", maintJwt, userJwt);
        } finally {
            app.stop();
        }
    }

    private static void assertErrorContracts(
            Javalin app,
            String path,
            String invalidQuery,
            String authorizedJwt,
            String forbiddenJwt) throws Exception {
        HttpResponse<String> badRequest = get(app, path + "?" + invalidQuery, authorizedJwt);
        assertEquals(400, badRequest.statusCode());
        Contracts.assertResponseMatchesContract("GET", path, badRequest);

        HttpResponse<String> unauthorized = get(app, path, null);
        assertEquals(401, unauthorized.statusCode());
        Contracts.assertResponseMatchesContract("GET", path, unauthorized);

        HttpResponse<String> forbidden = get(app, path, forbiddenJwt);
        assertEquals(403, forbidden.statusCode());
        Contracts.assertResponseMatchesContract("GET", path, forbidden);
    }

    @Test
    void health503MatchesUnhealthyContractWhenDynamoIsDown() throws Exception {
        Javalin app = startStubApp(false);
        try {
            HttpResponse<String> health = get(app, "/health", null);
            assertEquals(503, health.statusCode());
            Contracts.assertResponseMatchesContract("GET", "/health", health);
        } finally {
            app.stop();
        }
    }

    private static Javalin startStubApp(boolean healthy) {
        PeriodId day = new PeriodId("2026-11-09");
        ZoneId centro = new ZoneId("zone-centro");
        ZoneId norte = new ZoneId("zone-norte");

        AnalyticsHandlers handlers = new AnalyticsHandlers(
                new GetAnalyticsSummaryUseCase((type, period) -> new Lookup.NotFound<>(), CLOCK),
                new GetUsersDataMartUseCase((type, period, sortBy, limit, cursor) -> new UsersPage(
                        type,
                        day,
                        NOW,
                        new UsersSummary(10, 4, 6, 1, 2),
                        List.of(new UserMetrics(
                                new UserId("usr-42"),
                                Role.USER,
                                2,
                                0,
                                1,
                                1,
                                600L,
                                2.4,
                                1.9,
                                true,
                                NOW)),
                        "b2Zmc2V0PTEw")),
                new GetReservationsDataMartUseCase((type, period, zone, vType) -> new ReservationsView(
                        type,
                        day,
                        NOW,
                        List.of(new ReservationMetrics(
                                centro, VehicleType.BIKE, 10, 6, 1, 3, 4, 0.3, 0.1, 0.4, 0.6, null)))),
                new GetRidesDataMartUseCase((type, period, origin, dest, vType, slot) -> new RidesView(
                        type,
                        day,
                        NOW,
                        List.of(new RideMetrics(
                                centro,
                                norte,
                                VehicleType.SCOOTER,
                                new TimeSlotLabel("06-10"),
                                4,
                                2400L,
                                600.0,
                                10.0,
                                null,
                                null,
                                9.6,
                                2.4)))),
                new GetFleetDataMartUseCase((zone, vType) -> new FleetView(
                        NOW,
                        NOW,
                        List.of(
                                new FleetStateBreakdown(centro, VehicleType.BIKE, 5, 1, 1, 0, 1, 0, 0, 0, 0, 8, 8),
                                new FleetStateBreakdown(ZoneRef.NONE, VehicleType.SCOOTER, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0)))),
                new GetMaintenanceDataMartUseCase((type, period, zone, vType) -> new MaintenanceView(
                        type,
                        day,
                        NOW,
                        List.of(new MaintenanceMetrics(
                                centro,
                                VehicleType.BIKE,
                                2,
                                1,
                                1,
                                new WithdrawalsByReason(1, 0, 0, 0, 0),
                                1,
                                new CompletedByWork(1, 0, 0),
                                1800L,
                                1800.0,
                                0.5)))),
                new GetOperationsDataMartUseCase((type, period, src, dst, vType, strategy) -> new OperationsView(
                        type,
                        day,
                        NOW,
                        List.of(new OperationsMetrics(
                                norte,
                                centro,
                                VehicleType.BIKE,
                                RelocationStrategy.THRESHOLD_RULE,
                                2,
                                1,
                                1,
                                0.5,
                                6,
                                3,
                                900L,
                                900.0,
                                0L,
                                0.0,
                                1,
                                1.0)))),
                new GetDemandDataMartUseCase((grain, zone, vType, range, onlyHotspots) -> new DemandView(
                        grain,
                        NOW,
                        DemandThresholds.DEFAULT,
                        List.of(new DemandSlot(
                                new InstantRange(
                                        Instant.parse("2026-11-09T10:00:00Z"),
                                        Instant.parse("2026-11-09T11:00:00Z")),
                                centro,
                                grain == DemandGrain.ZONE_HOUR ? null : VehicleType.BIKE,
                                2,
                                12,
                                8,
                                4,
                                true,
                                BalanceStatus.DEFICIT,
                                1,
                                null)))),
                new RequestParser());

        HealthCheck dynamoCheck = new HealthCheck() {
            @Override
            public String name() {
                return "dynamodb";
            }

            @Override
            public boolean critical() {
                return true;
            }

            @Override
            public ProbeResult check() {
                return healthy ? new ProbeResult.Up() : new ProbeResult.Down("DynamoDB unreachable");
            }
        };

        return AnalyticsHttpApi.create(
                        new ObjectMapper(),
                        new TokenVerifier(SECRET),
                        new HealthCheckHandler("analytics-service", List.of(dynamoCheck)),
                        handlers)
                .start(0);
    }

    private static HttpResponse<String> get(Javalin app, String path, String bearer) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
                .timeout(Duration.ofSeconds(3))
                .GET();
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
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
