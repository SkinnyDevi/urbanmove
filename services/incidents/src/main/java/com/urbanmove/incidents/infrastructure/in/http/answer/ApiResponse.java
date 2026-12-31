package com.urbanmove.incidents.infrastructure.in.http.answer;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** Respuesta HTTP de una petición. */
public record ApiResponse(Context ctx) {

    public void send(Answer answer) {
        answer.headers().forEach(ctx::header);
        switch (answer) {
            case Resource resource -> send(resource.status(), "application/json", resource.body());
            case ApiProblem problem -> send(problem.status(), ApiProblem.CONTENT_TYPE, bodyOf(problem));
        }
    }

    /** Responde sin que la petición llegue a su operación. */
    public void rejectWith(ApiProblem problem) {
        send(problem);
        ctx.skipRemainingHandlers();
    }

    private JsonNode bodyOf(ApiProblem problem) {
        return problem.toJson(Optional.of(ctx.path()), CorrelationFilter.correlationIdOf(ctx.req()));
    }

    private void send(HttpStatus status, String contentType, JsonNode body) {
        ctx.status(status).contentType(contentType).result(body.toString().getBytes(StandardCharsets.UTF_8));
    }
}
