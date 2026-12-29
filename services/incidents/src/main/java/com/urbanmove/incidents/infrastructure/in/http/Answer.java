package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/** Respuesta de la API antes de escribirla. */
sealed interface Answer permits Answer.Resource, ApiProblem {

    /** Cabeceras propias de esta respuesta, aparte de las que llevan todas. */
    Map<String, String> headers();

    /** Resultado pedido, en JSON. */
    record Resource(HttpStatus status, JsonNode body, Map<String, String> headers) implements Answer {

        static Resource ok(JsonNode body) {
            return new Resource(HttpStatus.OK, body, Map.of());
        }

        static Resource created(JsonNode body, String location) {
            return new Resource(HttpStatus.CREATED, body, Map.of("Location", location));
        }
    }

    /** Respuesta HTTP de una petición. */
    record ApiResponse(Context ctx) {

        void send(Answer answer) {
            answer.headers().forEach(ctx::header);
            switch (answer) {
                case Resource resource -> send(resource.status(), "application/json", resource.body());
                case ApiProblem problem -> send(problem.status(), ApiProblem.CONTENT_TYPE, bodyOf(problem));
            }
        }

        /** Responde sin que la petición llegue a su operación. */
        void rejectWith(ApiProblem problem) {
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
}
