package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.architecture.model.access.Permission.HANDLE;
import static com.urbanmove.incidents.architecture.model.access.Permission.REPORT;
import static com.urbanmove.incidents.architecture.model.access.Permission.RETRY_RELAY;
import static com.urbanmove.incidents.architecture.model.access.Permission.VIEW_ALL;
import static com.urbanmove.incidents.architecture.model.access.Permission.VIEW_OWN;

import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.in.http.access.PublicRoute;
import com.urbanmove.incidents.infrastructure.in.http.access.RouteAccess;
import com.urbanmove.incidents.infrastructure.in.http.answer.Answer;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiResponse;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.http.MethodNotAllowedResponse;
import java.util.Objects;
import java.util.function.Function;
import org.eclipse.jetty.http.HttpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Operaciones del contrato, con los permisos que pide cada una. */
public final class IncidentsHttpApi {

    private static final Logger log = LoggerFactory.getLogger(IncidentsHttpApi.class);
    private static final String INCIDENTS = "/incidents";
    private static final String INCIDENT = INCIDENTS + "/{incidentId}";

    private final IncidentHandlers incidents;
    private final ActionHandlers actions;
    private final AccessControl access;
    private final Handler health;

    public IncidentsHttpApi(UseCases useCases, TokenVerifier tokens, CurrentRequest currentRequest, Handler health) {
        this.incidents = new IncidentHandlers(useCases.report(), useCases.get(), useCases.list());
        this.actions = new ActionHandlers(useCases.perform());
        this.access = new AccessControl(tokens, currentRequest);
        this.health = Objects.requireNonNull(health, "health");
    }

    void registerIn(RoutesConfig routes) {
        routes.beforeMatched(IncidentsHttpApi::rejectHead);
        routes.beforeMatched(access);
        routes.get("/health", health, new PublicRoute());
        routes.post(INCIDENTS, answering(incidents::report), RouteAccess.withAnyOf(REPORT));
        routes.get(INCIDENTS, answering(incidents::list), RouteAccess.withAnyOf(VIEW_OWN, VIEW_ALL));
        routes.get(INCIDENT, answering(incidents::get), RouteAccess.withAnyOf(VIEW_OWN, VIEW_ALL));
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
                    ApiProblem.protocol(HttpStatus.METHOD_NOT_ALLOWED).withHeader("Allow", HandlerType.GET.name()));
        }
    }

    private static Handler answering(Function<RequestParser, Answer> operation) {
        return ctx -> new ApiResponse(ctx).send(operation.apply(new RequestParser(ctx)));
    }

    /** Casos de uso que ofrece la API. */
    public record UseCases(
            ReportIncident report, GetIncident get, ListIncidents list, PerformIncidentAction perform) {}

    /** Respuesta a los errores de protocolo y a los inesperados; los previstos son respuestas normales. */
    private record ApiErrors(RoutesConfig routes) {

        void register() {
            routes.exception(MethodNotAllowedResponse.class, ApiErrors::answerWithAllowedMethods);
            routes.exception(HttpResponseException.class, (failure, ctx) -> answer(failure.getStatus(), ctx));
            routes.exception(Exception.class, ApiErrors::answerToUnexpected);
            routes.error(HttpStatus.INTERNAL_SERVER_ERROR, ctx -> new ApiResponse(ctx).send(ApiProblem.internal()));
        }

        private static void answerWithAllowedMethods(MethodNotAllowedResponse failure, Context ctx) {
            new ApiResponse(ctx).send(ApiProblem.protocol(HttpStatus.METHOD_NOT_ALLOWED)
                    .withHeader("Allow", String.join(", ", failure.getDetails().values())));
        }

        /** Jetty señala con `HttpException` un cuerpo cortado o mal codificado, que no es un fallo del servicio. */
        private static void answerToUnexpected(Exception failure, Context ctx) {
            if (failure instanceof HttpException unreadable) {
                answer(unreadable.getCode(), ctx);
                return;
            }
            log.atError().setCause(failure).log("Request failed unexpectedly");
            ctx.status(HttpStatus.INTERNAL_SERVER_ERROR);
        }

        private static void answer(int status, Context ctx) {
            new ApiResponse(ctx).send(ApiProblem.protocol(HttpStatus.forStatus(status)));
        }
    }
}
