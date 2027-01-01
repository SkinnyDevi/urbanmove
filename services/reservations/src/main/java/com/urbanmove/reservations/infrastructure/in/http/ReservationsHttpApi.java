package com.urbanmove.reservations.infrastructure.in.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.http.access.HttpRole;
import com.urbanmove.reservations.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.reservations.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador primario HTTP (Javalin 7) del servicio `reservations` conforme a RFC 7807. */
public final class ReservationsHttpApi {

    public static final String PROBLEM_JSON = "application/problem+json";

    private static final Logger log = LoggerFactory.getLogger(ReservationsHttpApi.class);

    private ReservationsHttpApi() {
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
            ReservationRoutes routes) {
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
            if (routes != null) {
                routes.register(config);
            }
            registerErrorHandlers(config);
        });
    }

    private static void registerFilters(
            JavalinConfig config, TokenVerifier tokenVerifier, RequestContextHolder requestContextHolder) {
        config.routes.before(ctx -> RequestAttributes.bindRequestContext(ctx, requestContextHolder));
        config.routes.beforeMatched(ctx -> authorize(ctx, tokenVerifier));
        config.routes.after(_ -> RequestAttributes.clearRequestContext(requestContextHolder));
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
        RequestAttributes.setCaller(ctx, caller);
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
        body.put("correlationId", RequestAttributes.correlationId(ctx));
        body.putAll(extra);
        ctx.status(status).json(body).contentType(PROBLEM_JSON);
    }
}
