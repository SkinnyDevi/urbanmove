package com.urbanmove.rides.infrastructure.in.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.infrastructure.http.context.RequestContext;
import com.urbanmove.rides.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.rides.infrastructure.in.http.access.HttpRole;
import com.urbanmove.rides.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.rides.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.rides.infrastructure.logging.JsonLogEncoder;
import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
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

/** Adaptador primario HTTP (Javalin 7) del servicio `rides` conforme a RFC 7807. */
public final class RidesHttpApi {

    public static final String CORRELATION_HEADER = "X-Correlation-Id";
    public static final String PROBLEM_JSON = "application/problem+json";

    private static final Logger log = LoggerFactory.getLogger(RidesHttpApi.class);
    private static final String CALLER_ATTR = "caller";
    private static final String CORRELATION_ATTR = "correlationId";
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private RidesHttpApi() {
    }

    public static Javalin create(
            ObjectMapper json,
            TokenVerifier tokenVerifier,
            Handler healthHandler,
            RequestContextHolder requestContextHolder) {
        return create(json, tokenVerifier, healthHandler, requestContextHolder, null);
    }

    public static Javalin create(
            ObjectMapper json,
            TokenVerifier tokenVerifier,
            Handler healthHandler,
            RequestContextHolder requestContextHolder,
            RideHandlers handlers) {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(tokenVerifier, "tokenVerifier");
        Objects.requireNonNull(healthHandler, "healthHandler");
        Objects.requireNonNull(requestContextHolder, "requestContextHolder");

        return Javalin.create(config -> {
            config.jsonMapper(new JavalinJackson(json, false));
            config.http.prefer405over404 = true;
            config.startup.showJavalinBanner = false;

            registerFilters(config, tokenVerifier, requestContextHolder);
            config.routes.get("/health", healthHandler);
            if (handlers != null) {
                registerRideRoutes(config, handlers);
            }
            registerErrorHandlers(config);
        });
    }

    private static void registerFilters(
            JavalinConfig config, TokenVerifier tokenVerifier, RequestContextHolder requestContextHolder) {
        config.routes.before(ctx -> bindRequestContext(ctx, requestContextHolder));
        config.routes.beforeMatched(ctx -> authorize(ctx, tokenVerifier));
        config.routes.after(ctx -> clearRequestContext(requestContextHolder));
    }

    private static void registerRideRoutes(JavalinConfig config, RideHandlers handlers) {
        config.routes.post("/rides", handlers::start, HttpRole.HUMAN_USER);
        config.routes.get("/rides", handlers::list, HttpRole.USER, HttpRole.MAINTENANCE, HttpRole.ADMIN);
        config.routes.get(
                "/rides/{rideId}", handlers::getById, HttpRole.USER, HttpRole.MAINTENANCE, HttpRole.ADMIN);
        config.routes.post("/rides/{rideId}/finish", handlers::finish, HttpRole.USER, HttpRole.ADMIN);
    }

    private static void registerErrorHandlers(JavalinConfig config) {
        config.routes.exception(ApiProblem.class, (e, ctx) ->
                problem(ctx, e.status(), e.type(), e.title(), e.getMessage(), e.extensions()));
        config.routes.exception(HttpResponseException.class, (e, ctx) -> {
            HttpStatus status = HttpStatus.forStatus(e.getStatus());
            String type = "/problems/" + status.name().toLowerCase(Locale.ROOT).replace('_', '-');
            problem(ctx, status, type, status.getMessage(), e.getMessage(), Map.of());
        });
        config.routes.exception(Exception.class, (e, ctx) -> {
            log.error("Unexpected error handling request", e);
            HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
            problem(ctx, status, "/problems/internal", status.getMessage(), "Unexpected error.", Map.of());
        });
    }

    static Caller caller(Context ctx) {
        return Objects.requireNonNull(ctx.attribute(CALLER_ATTR), "Authenticated caller missing");
    }

    static String correlationId(Context ctx) {
        String id = ctx.attribute(CORRELATION_ATTR);
        return id != null ? id : UUID.randomUUID().toString();
    }

    private static void bindRequestContext(Context ctx, RequestContextHolder requestContextHolder) {
        String correlationId = validOrNew(ctx.header(CORRELATION_HEADER));
        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        ctx.attribute(CORRELATION_ATTR, correlationId);
        ctx.header(CORRELATION_HEADER, correlationId);
        requestContextHolder.set(new RequestContext(ctx.header("Authorization"), correlationId));
    }

    private static void clearRequestContext(RequestContextHolder requestContextHolder) {
        MDC.remove(JsonLogEncoder.CORRELATION_ID);
        requestContextHolder.clear();
    }

    private static String validOrNew(String header) {
        if (header != null) {
            String trimmed = header.trim();
            if (CANONICAL_UUID.matcher(trimmed).matches()) {
                return UUID.fromString(trimmed).toString();
            }
        }
        return UUID.randomUUID().toString();
    }

    private static void authorize(Context ctx, TokenVerifier tokenVerifier) {
        Set<RouteRole> allowed = ctx.routeRoles();
        if (allowed.isEmpty()) {
            return;
        }
        Caller caller = tokenVerifier.verify(ctx.header("Authorization"));
        boolean permitted = allowed.stream()
                .filter(HttpRole.class::isInstance)
                .map(HttpRole.class::cast)
                .anyMatch(routeRole -> routeRole.allows(caller));
        if (!permitted) {
            throw ApiProblem.forbidden();
        }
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
        if (detail != null && !detail.isBlank()) {
            body.put("detail", detail);
        }
        body.put("instance", ctx.path());
        body.put("correlationId", correlationId(ctx));
        body.putAll(extra);
        ctx.status(status).json(body).contentType(PROBLEM_JSON);
    }
}
