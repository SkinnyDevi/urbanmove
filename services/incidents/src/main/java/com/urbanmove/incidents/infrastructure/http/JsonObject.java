package com.urbanmove.incidents.infrastructure.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Objeto JSON recibido de otro servicio, del que solo se leen los campos que hacen falta. */
public record JsonObject(JsonNode node) {

    private static final ObjectReader READER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()
            .reader();

    /** Vacío si el texto no es un objeto JSON completo. */
    public static Optional<JsonObject> parse(String text) {
        try {
            return Optional.of(READER.readTree(text)).filter(JsonNode::isObject).map(JsonObject::new);
        } catch (JsonProcessingException malformed) {
            return Optional.empty();
        }
    }

    /** Vacío si el campo falta, no es un texto o no cumple las reglas de `parser`. */
    public <T> Optional<T> value(String field, Function<String, ParseResult<T>> parser) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            return Optional.empty();
        }
        return switch (parser.apply(value.textValue())) {
            case Valid<T>(var parsed) -> Optional.of(parsed);
            case Invalid<T> ignored -> Optional.empty();
        };
    }

    /** Vacío si el campo falta o no es una lista de objetos. */
    public Optional<List<JsonObject>> objects(String field) {
        JsonNode array = node.path(field);
        if (!array.isArray()) {
            return Optional.empty();
        }
        List<JsonObject> objects = new ArrayList<>();
        for (JsonNode element : array) {
            if (!element.isObject()) {
                return Optional.empty();
            }
            objects.add(new JsonObject(element));
        }
        return Optional.of(objects);
    }
}
