package com.urbanmove.analytics.infrastructure.in.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.infrastructure.logging.JsonLogEncoder;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.json.JavalinJackson;
import io.javalin.security.RouteRole;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** Adaptador primario HTTP (Javalin 7) conforme a `docs/contracts/openapi/analytics.yaml`. */
public final class AnalyticsHttpApi {

    public static final String CORRELATION_HEADER = "X-Correlation-Id";
    public static final String PROBLEM_JSON = "application/problem+json";

    private static final Logger log = LoggerFactory.getLogger(AnalyticsHttpApi.class);
    private static final String CALLER_ATTR = "caller";
    private static final String CORRELATION_ATTR = "correlationId";
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private AnalyticsHttpApi() {
    }

    public static Javalin create(
            ObjectMapper json,
            TokenVerifier tokenVerifier,
            Handler healthHandler,
            AnalyticsHandlers handlers) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(tokenVerifier, "tokenVerifier");
        Objects.requireNonNull(healthHandler, "healthHandler");
        Objects.requireNonNull(handlers, "handlers");

        return Javalin.create(config -> {
            config.jsonMapper(new JavalinJackson(json, false));
            config.http.prefer405over404 = true;
            config.startup.showJavalinBanner = false;

            config.routes.before(AnalyticsHttpApi::bindCorrelationId);
            config.routes.beforeMatched(ctx -> authorize(ctx, tokenVerifier));
            config.routes.after(ctx -> MDC.remove(JsonLogEncoder.CORRELATION_ID));

            registerRoutes(config, healthHandler, handlers);
            registerExceptionHandlers(config);
        });
    }

    private static void registerRoutes(
            io.javalin.config.JavalinConfig config,
            Handler healthHandler,
            AnalyticsHandlers handlers) {
        config.routes.get("/health", healthHandler);
        config.routes.get("/analytics/summary", handlers::getSummary, HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get("/analytics/datamarts/users", handlers::getUsers, HttpRole.ADMIN);
        config.routes.get(
                "/analytics/datamarts/reservations",
                handlers::getReservations,
                HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get("/analytics/datamarts/rides", handlers::getRides, HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get("/analytics/datamarts/fleet", handlers::getFleet, HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get(
                "/analytics/datamarts/maintenance",
                handlers::getMaintenance,
                HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get(
                "/analytics/datamarts/operations",
                handlers::getOperations,
                HttpRole.MAINTENANCE_OR_ADMIN);
        config.routes.get("/analytics/datamarts/demand", handlers::getDemand, HttpRole.MAINTENANCE_OR_ADMIN);
    }

    private static void registerExceptionHandlers(io.javalin.config.JavalinConfig config) {
        config.routes.exception(ApiProblem.class, (apiProblem, ctx) -> problem(
                ctx, apiProblem.status(), apiProblem.type(), apiProblem.title(),
                apiProblem.getMessage(), apiProblem.extensions()));
        config.routes.exception(HttpResponseException.class, (httpException, ctx) -> {
            HttpStatus status = HttpStatus.forStatus(httpException.getStatus());
            String type = "/problems/" + status.name().toLowerCase(Locale.ROOT).replace('_', '-');
            problem(ctx, status, type, status.getMessage(), httpException.getMessage(), Map.of());
        });
        config.routes.exception(Exception.class, (exception, ctx) -> {
            log.error("Unexpected error handling request", exception);
            problem(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "/problems/internal",
                    HttpStatus.INTERNAL_SERVER_ERROR.getMessage(),
                    "Unexpected error.",
                    Map.of());
        });
    }

    static Caller caller(Context ctx) {
        return Objects.requireNonNull(ctx.attribute(CALLER_ATTR), "Authenticated caller missing");
    }

    static String correlationId(Context ctx) {
        String id = ctx.attribute(CORRELATION_ATTR);
        return id != null ? id : UUID.randomUUID().toString();
    }

    private static void bindCorrelationId(Context ctx) {
        String correlationId = validOrNew(ctx.header(CORRELATION_HEADER));
        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        ctx.attribute(CORRELATION_ATTR, correlationId);
        ctx.header(CORRELATION_HEADER, correlationId);
    }

    private static String validOrNew(String header) {
        if (header != null) {
            String trimmed = header.trim();
            if (CANONICAL_UUID.matcher(trimmed).matches())
                return UUID.fromString(trimmed).toString();
        }
        return UUID.randomUUID().toString();
    }

    private static void authorize(Context ctx, TokenVerifier tokenVerifier) {
        Set<RouteRole> allowed = ctx.routeRoles();
        if (allowed.isEmpty())
            return;

        Caller caller = tokenVerifier.verify(ctx.header("Authorization"));
        boolean permitted = allowed.stream()
                .filter(HttpRole.class::isInstance)
                .map(HttpRole.class::cast)
                .anyMatch(routeRole -> routeRole.allows(caller));
        if (!permitted)
            throw ApiProblem.forbidden();

        ctx.attribute(CALLER_ATTR, caller);
    }

    private static void problem(
            Context ctx,
            HttpStatus status,
            String type,
            String title,
            String detail,
            Map<String, Object> extra) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("title", title);
        body.put("status", status.getCode());
        if (detail != null && !detail.isBlank())
            body.put("detail", detail);

        body.put("instance", ctx.path());
        body.put("correlationId", correlationId(ctx));
        body.putAll(extra);
        ctx.status(status).json(body).contentType(PROBLEM_JSON);
    }
}
