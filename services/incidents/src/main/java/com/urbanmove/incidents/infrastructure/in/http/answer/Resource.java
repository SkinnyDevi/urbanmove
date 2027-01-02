package com.urbanmove.incidents.infrastructure.in.http.answer;

import com.fasterxml.jackson.databind.JsonNode;
import io.javalin.http.HttpStatus;
import java.util.Map;

/** Resultado pedido, en JSON. */
public record Resource(HttpStatus status, JsonNode body, Map<String, String> headers) implements Answer {

    public static Resource ok(JsonNode body) {
        return new Resource(HttpStatus.OK, body, Map.of());
    }

    public static Resource created(JsonNode body, String location) {
        return new Resource(HttpStatus.CREATED, body, Map.of("Location", location));
    }
}
