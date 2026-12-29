package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** Respuesta HTTP de una petición. */
record ApiResponse(Context ctx) {

    void send(Answer answer) {
        answer.headers().forEach(ctx::header);
        switch (answer) {
            case Answer.Resource resource -> send(resource.status(), "application/json", resource.body());
            case Problem problem -> send(problem.status(), ProblemBody.CONTENT_TYPE, bodyOf(problem));
        }
    }

    /** Responde sin que la petición llegue a su operación. */
    void rejectWith(Problem problem) {
        send(problem);
        ctx.skipRemainingHandlers();
    }

    private JsonNode bodyOf(Problem problem) {
        return new ProblemBody(problem, Optional.of(ctx.path()), CorrelationFilter.correlationIdOf(ctx.req()))
                .toJson();
    }

    private void send(HttpStatus status, String contentType, JsonNode body) {
        ctx.status(status).contentType(contentType).result(body.toString().getBytes(StandardCharsets.UTF_8));
    }
}
