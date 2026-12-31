package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest.RequestContext;
import com.urbanmove.incidents.infrastructure.in.http.TokenVerifier.BearerToken;
import com.urbanmove.incidents.infrastructure.in.http.TokenVerifier.TokenVerification;
import com.urbanmove.incidents.infrastructure.in.http.access.PermittedRoute;
import com.urbanmove.incidents.infrastructure.in.http.access.PublicRoute;
import com.urbanmove.incidents.infrastructure.in.http.access.RouteAccess;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiResponse;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.util.Objects;
import java.util.Optional;

/** Comprueba el token y los permisos antes de leer nada más de la petición. */
final class AccessControl implements Handler {

    private final TokenVerifier tokens;
    private final CurrentRequest currentRequest;

    AccessControl(TokenVerifier tokens, CurrentRequest currentRequest) {
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.currentRequest = Objects.requireNonNull(currentRequest, "currentRequest");
    }

    @Override
    public void handle(Context ctx) {
        switch (accessOf(ctx)) {
            case PublicRoute ignored -> { }
            case PermittedRoute permitted -> Optional.ofNullable(ctx.header("Authorization"))
                    .flatMap(BearerToken::from)
                    .ifPresentOrElse(
                            token -> check(token, permitted, ctx),
                            () -> new ApiResponse(ctx).rejectWith(ApiProblem.unauthorized()));
        }
    }

    /** Una ruta que no declara su acceso no se puede usar. */
    private static RouteAccess accessOf(Context ctx) {
        return ctx.routeRoles().stream()
                .map(RouteAccess.class::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Route without declared access"));
    }

    private void check(BearerToken token, PermittedRoute permitted, Context ctx) {
        switch (tokens.verify(token)) {
            case TokenVerification.Rejected ignored -> new ApiResponse(ctx).rejectWith(ApiProblem.unauthorized());
            case TokenVerification.WithoutRole ignored -> new ApiResponse(ctx).rejectWith(ApiProblem.forbidden());
            case TokenVerification.Authenticated(var caller) when !permitted.admits(caller) ->
                    new ApiResponse(ctx).rejectWith(ApiProblem.forbidden());
            case TokenVerification.Authenticated(var caller) -> admit(caller, token, ctx);
        }
    }

    private void admit(Caller caller, BearerToken token, Context ctx) {
        ctx.attribute(RequestParser.CALLER, caller);
        currentRequest.begin(
                new RequestContext(token.authorization(), CorrelationFilter.correlationIdOf(ctx.req())));
    }
}
