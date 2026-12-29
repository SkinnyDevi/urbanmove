package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.architecture.model.access.Permission.HANDLE;
import static com.urbanmove.incidents.architecture.model.access.Permission.REPORT;
import static com.urbanmove.incidents.architecture.model.access.Permission.RETRY_RELAY;
import static com.urbanmove.incidents.architecture.model.access.Permission.VIEW_ALL;
import static com.urbanmove.incidents.architecture.model.access.Permission.VIEW_OWN;

import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.security.TokenVerifier;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.function.Function;

/** Operaciones del contrato, con los permisos que pide cada una. */
public final class IncidentsApi {

    private static final String INCIDENTS = "/incidents";
    private static final String INCIDENT = INCIDENTS + "/{incidentId}";

    private final ReportHandler reports;
    private final QueryHandlers queries;
    private final ActionHandlers actions;
    private final AccessControl access;
    private final Handler health;

    public IncidentsApi(UseCases useCases, TokenVerifier tokens, CurrentRequest currentRequest, Handler health) {
        this.reports = new ReportHandler(useCases.report());
        this.queries = new QueryHandlers(useCases.get(), useCases.list());
        this.actions = new ActionHandlers(useCases.perform());
        this.access = new AccessControl(tokens, currentRequest);
        this.health = Objects.requireNonNull(health, "health");
    }

    void registerIn(RoutesConfig routes) {
        routes.beforeMatched(IncidentsApi::rejectHead);
        routes.beforeMatched(access);
        routes.get("/health", health, new RouteAccess.Open());
        routes.post(INCIDENTS, answering(reports::report), RouteAccess.withAnyOf(REPORT));
        routes.get(INCIDENTS, answering(queries::list), RouteAccess.withAnyOf(VIEW_OWN, VIEW_ALL));
        routes.get(INCIDENT, answering(queries::get), RouteAccess.withAnyOf(VIEW_OWN, VIEW_ALL));
        routes.post(INCIDENT + "/start", answering(actions::start), RouteAccess.withAnyOf(HANDLE));
        routes.post(INCIDENT + "/resolve", answering(actions::resolve), RouteAccess.withAnyOf(HANDLE));
        routes.post(INCIDENT + "/reject", answering(actions::reject), RouteAccess.withAnyOf(HANDLE));
        routes.post(INCIDENT + "/retry-relay", answering(actions::retryRelay), RouteAccess.withAnyOf(RETRY_RELAY));
        new ApiErrors(routes).register();
    }

    /** Javalin contestaría 200 a un HEAD en cualquier ruta GET sin ejecutarla, también con el servicio caído. */
    private static void rejectHead(Context ctx) {
        if (ctx.method() == HandlerType.HEAD) {
            new ApiResponse(ctx).rejectWith(
                    Problem.protocol(HttpStatus.METHOD_NOT_ALLOWED).withHeader("Allow", HandlerType.GET.name()));
        }
    }

    private static Handler answering(Function<ApiRequest, Answer> operation) {
        return ctx -> new ApiResponse(ctx).send(operation.apply(new ApiRequest(ctx)));
    }
}
