package com.urbanmove.incidents.infrastructure.in.http;

import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.http.MethodNotAllowedResponse;
import org.eclipse.jetty.http.HttpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Respuesta a los errores de protocolo y a los inesperados; los previstos son respuestas normales. */
record ApiErrors(RoutesConfig routes) {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    void register() {
        routes.exception(MethodNotAllowedResponse.class, ApiErrors::answerWithAllowedMethods);
        routes.exception(HttpResponseException.class, (failure, ctx) -> answer(failure.getStatus(), ctx));
        routes.exception(Exception.class, ApiErrors::answerToUnexpected);
        routes.error(HttpStatus.INTERNAL_SERVER_ERROR, ctx -> new ApiResponse(ctx).send(Problem.internal()));
    }

    private static void answerWithAllowedMethods(MethodNotAllowedResponse failure, Context ctx) {
        new ApiResponse(ctx).send(Problem.protocol(HttpStatus.METHOD_NOT_ALLOWED)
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
        new ApiResponse(ctx).send(Problem.protocol(HttpStatus.forStatus(status)));
    }
}
