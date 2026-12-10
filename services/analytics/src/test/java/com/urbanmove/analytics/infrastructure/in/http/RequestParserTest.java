package com.urbanmove.analytics.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.RoleSet;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import io.javalin.Javalin;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class RequestParserTest {

    private static final Caller ADMIN = new Caller.Human(new UserId("usr-1"), RoleSet.of(Role.ADMIN));
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Test
    void parsesDefaultsAndValidQueryParameters() throws Exception {
        RequestParser parser = new RequestParser();
        AtomicReference<Object> parsed = new AtomicReference<>();

        Javalin app = Javalin.create(cfg -> {
            cfg.startup.showJavalinBanner = false;
            cfg.routes.get("/users", ctx -> {
                parsed.set(parser.parseUsers(ctx, ADMIN));
                ctx.status(200);
            });
            cfg.routes.get("/demand", ctx -> {
                parsed.set(parser.parseDemand(ctx, ADMIN));
                ctx.status(200);
            });
            cfg.routes.get("/operations", ctx -> {
                parsed.set(parser.parseOperations(ctx, ADMIN));
                ctx.status(200);
            });
            cfg.routes.get("/rides", ctx -> {
                parsed.set(parser.parseRides(ctx, ADMIN));
                ctx.status(200);
            });
        }).start(0);

        try {
            String cursor = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("offset=25".getBytes());
            HttpResponse<String> usersRes = get(app, "/users?cursor=" + cursor);
            assertEquals(200, usersRes.statusCode());
            var usersQuery = (com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart.Query) parsed.get();
            assertEquals(PeriodType.DAY, usersQuery.periodType());
            assertNull(usersQuery.period());
            assertEquals(UserSortField.RIDES_COUNT, usersQuery.sortBy());
            assertEquals(50, usersQuery.limit());
            assertEquals(cursor, usersQuery.cursor());

            HttpResponse<String> demandRes = get(app,
                    "/demand?grain=ZONE_HOUR&zoneId=zone-centro&vehicleType=BIKE"
                            + "&from=2026-11-09T00:00:00Z&to=2026-11-09T03:00:00Z&onlyHotspots=true");
            assertEquals(200, demandRes.statusCode());
            var demandQuery =
                    (com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart.Query) parsed.get();
            assertEquals(DemandGrain.ZONE_HOUR, demandQuery.grain());
            assertEquals(new ZoneId("zone-centro"), demandQuery.zoneId());
            assertEquals(VehicleType.BIKE, demandQuery.vehicleType());
            assertEquals(Instant.parse("2026-11-09T00:00:00Z"), demandQuery.range().start());
            assertEquals(Instant.parse("2026-11-09T03:00:00Z"), demandQuery.range().end());
            assertTrue(demandQuery.onlyHotspots());

            HttpResponse<String> opsRes = get(app,
                    "/operations?periodType=WEEK&period=2026-W46&sourceZoneId=zone-norte"
                            + "&targetZoneId=zone-centro&vehicleType=SCOOTER&strategy=THRESHOLD_RULE");
            assertEquals(200, opsRes.statusCode());
            var opsQuery =
                    (com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart.Query) parsed.get();
            assertEquals(PeriodType.WEEK, opsQuery.periodType());
            assertEquals(new PeriodId("2026-W46"), opsQuery.period());
            assertEquals(new ZoneId("zone-norte"), opsQuery.sourceZoneId());
            assertEquals(new ZoneId("zone-centro"), opsQuery.targetZoneId());
            assertEquals(VehicleType.SCOOTER, opsQuery.vehicleType());
            assertEquals(RelocationStrategy.THRESHOLD_RULE, opsQuery.strategy());

            HttpResponse<String> ridesRes = get(app, "/rides?timeSlot=06-10");
            assertEquals(200, ridesRes.statusCode());
            var ridesQuery =
                    (com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart.Query) parsed.get();
            assertEquals(new TimeSlotLabel("06-10"), ridesQuery.timeSlot());
        } finally {
            app.stop();
        }
    }

    @Test
    void accumulatesAllFieldErrorsIntoSingleValidationProblem() throws Exception {
        RequestParser parser = new RequestParser();
        AtomicReference<ApiProblem> captured = new AtomicReference<>();

        Javalin app = Javalin.create(cfg -> {
            cfg.startup.showJavalinBanner = false;
            cfg.routes.get("/users", ctx -> {
                captured.set(assertThrows(ApiProblem.class, () -> parser.parseUsers(ctx, ADMIN)));
                ctx.status(400);
            });
            cfg.routes.get("/demand", ctx -> {
                captured.set(assertThrows(ApiProblem.class, () -> parser.parseDemand(ctx, ADMIN)));
                ctx.status(400);
            });
        }).start(0);

        try {
            get(app, "/users?periodType=HOUR&period=x&sortBy=bad&limit=201&cursor=not-valid!!!");
            ApiProblem usersProblem = captured.get();
            assertEquals("/problems/validation", usersProblem.type());
            @SuppressWarnings("unchecked")
            List<ApiProblem.FieldError> userErrors =
                    (List<ApiProblem.FieldError>) usersProblem.extensions().get("errors");
            assertEquals(5, userErrors.size());
            assertEquals(
                    List.of("periodType", "period", "sortBy", "limit", "cursor"),
                    userErrors.stream().map(ApiProblem.FieldError::field).toList());

            get(app, "/demand?grain=ALL&zoneId=BAD&from=2026-11-10T10:00:00Z&to=2026-11-09T10:00:00Z&onlyHotspots=yes");
            ApiProblem demandProblem = captured.get();
            @SuppressWarnings("unchecked")
            List<ApiProblem.FieldError> demandErrors =
                    (List<ApiProblem.FieldError>) demandProblem.extensions().get("errors");
            assertFalse(demandErrors.isEmpty());
            assertTrue(demandErrors.stream().anyMatch(e -> "grain".equals(e.field())));
            assertTrue(demandErrors.stream().anyMatch(e -> "zoneId".equals(e.field())));
            assertTrue(demandErrors.stream().anyMatch(e -> "from".equals(e.field())));
            assertTrue(demandErrors.stream().anyMatch(e -> "onlyHotspots".equals(e.field())));
        } finally {
            app.stop();
        }
    }

    private static HttpResponse<String> get(Javalin app, String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
