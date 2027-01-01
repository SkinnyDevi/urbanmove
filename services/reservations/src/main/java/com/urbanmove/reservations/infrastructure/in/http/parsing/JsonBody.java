package com.urbanmove.reservations.infrastructure.in.http.parsing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.reservations.architecture.model.ParseResult;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Cuerpo JSON de una petición; cada lectura anota en `errors` lo que no cumple el contrato. */
record JsonBody(ObjectNode root, FieldErrors errors) {

    /** Vacío, con el error ya anotado, si el cuerpo no es un objeto JSON. */
    static Optional<JsonBody> read(ObjectMapper json, String rawBody, Set<String> allowedFields, FieldErrors errors) {
        if (rawBody == null || rawBody.isBlank()) {
            errors.add("body", "must be a JSON object");
            return Optional.empty();
        }
        try {
            if (!(json.readTree(rawBody) instanceof ObjectNode root)) {
                errors.add("body", "must be a JSON object");
                return Optional.empty();
            }
            JsonBody body = new JsonBody(root, errors);
            body.rejectFieldsOutside(allowedFields);
            return Optional.of(body);
        } catch (JsonProcessingException _) {
            errors.add("body", "must be valid JSON");
            return Optional.empty();
        }
    }

    private void rejectFieldsOutside(Set<String> allowedFields) {
        root.fieldNames().forEachRemaining(field -> {
            if (!allowedFields.contains(field)) {
                errors.add(field, "unknown field");
            }
        });
    }

    <T> Optional<T> requiredText(String field, Function<String, ParseResult<T>> parser) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            errors.add(field, "is required");
            return Optional.empty();
        }
        return text(field, node, parser);
    }

    /** El campo puede faltar, pero no ser `null`. */
    <T> Optional<T> optionalText(String field, Function<String, ParseResult<T>> parser) {
        return root.has(field) ? text(field, root.get(field), parser) : Optional.empty();
    }

    /** El campo puede faltar, pero no ser `null`; `50.0` cuenta como entero, igual que en JSON Schema. */
    Optional<Integer> optionalInteger(String field, int min, int max) {
        if (!root.has(field)) {
            return Optional.empty();
        }
        Optional<Integer> value = exactInteger(root.get(field))
                .filter(integer -> integer >= min && integer <= max)
                .map(Long::intValue);
        if (value.isEmpty()) {
            errors.add(field, "must be an integer between " + min + " and " + max);
        }
        return value;
    }

    private <T> Optional<T> text(String field, JsonNode node, Function<String, ParseResult<T>> parser) {
        if (!node.isTextual()) {
            errors.add(field, "must be a string");
            return Optional.empty();
        }
        return Optional.ofNullable(errors.collect(parser.apply(node.asText()), field));
    }

    private static Optional<Long> exactInteger(JsonNode node) {
        if (!node.isNumber()) {
            return Optional.empty();
        }
        if (node.isIntegralNumber()) {
            return node.canConvertToLong() ? Optional.of(node.longValue()) : Optional.empty();
        }
        try {
            BigDecimal decimal = node.decimalValue();
            return Optional.of(decimal.longValueExact());
        } catch (ArithmeticException _) {
            return Optional.empty();
        }
    }
}
