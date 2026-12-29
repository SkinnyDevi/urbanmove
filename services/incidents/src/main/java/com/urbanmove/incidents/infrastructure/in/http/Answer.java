package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.JsonNode;
import io.javalin.http.HttpStatus;
import java.util.Map;

/** Respuesta de la API antes de escribirla. */
sealed interface Answer permits Answer.Resource, Problem {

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
}
