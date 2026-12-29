package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.http.RequestContext;
import com.urbanmove.incidents.infrastructure.security.BearerToken;
import com.urbanmove.incidents.infrastructure.security.TokenVerification;
import com.urbanmove.incidents.infrastructure.security.TokenVerifier;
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
            case RouteAccess.Open ignored -> { }
            case RouteAccess.Permitted permitted -> Optional.ofNullable(ctx.header("Authorization"))
                    .flatMap(BearerToken::from)
                    .ifPresentOrElse(
                            token -> check(token, permitted, ctx),
                            () -> new ApiResponse(ctx).rejectWith(Problem.unauthorized()));
        }
    }

    /** Una ruta que no declara su acceso no se puede usar. */
    private static RouteAccess accessOf(Context ctx) {
        return ctx.routeRoles().stream()
                .map(RouteAccess.class::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Route without declared access"));
    }

    private void check(BearerToken token, RouteAccess.Permitted permitted, Context ctx) {
        switch (tokens.verify(token)) {
            case TokenVerification.Rejected ignored -> new ApiResponse(ctx).rejectWith(Problem.unauthorized());
            case TokenVerification.WithoutRole ignored -> new ApiResponse(ctx).rejectWith(Problem.forbidden());
            case TokenVerification.Authenticated(var caller) when !permitted.admits(caller) ->
                    new ApiResponse(ctx).rejectWith(Problem.forbidden());
            case TokenVerification.Authenticated(var caller) -> admit(caller, token, ctx);
        }
    }

    private void admit(Caller caller, BearerToken token, Context ctx) {
        ctx.attribute(ApiRequest.CALLER, caller);
        currentRequest.begin(
                new RequestContext(token.authorization(), CorrelationFilter.correlationIdOf(ctx.req())));
    }
}
