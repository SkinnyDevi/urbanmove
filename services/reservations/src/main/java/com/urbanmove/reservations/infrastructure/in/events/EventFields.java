package com.urbanmove.reservations.infrastructure.in.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.reservations.architecture.model.ParseResult;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Lectura estricta de los campos de un evento; `prefix` completa la ruta con la que se nombra un valor mal formado. */
record EventFields(JsonNode node, String prefix) {

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    static EventFields ofEnvelope(JsonNode root) {
        return new EventFields(root, "");
    }

    EventFields payload() {
        JsonNode payload = node.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new MalformedEventException("Missing or invalid payload object");
        }
        return new EventFields(payload, "payload.");
    }

    String text(String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new MalformedEventException("Missing or invalid field '" + field + "'");
        }
        return value.asText();
    }

    UUID uuid(String field) {
        return canonicalUuid(text(field))
                .orElseThrow(() -> new MalformedEventException("Field '" + prefix + field + "' must be a valid UUID"));
    }

    Instant instant(String field) {
        String raw = text(field);
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            throw new MalformedEventException(
                    "Field '" + prefix + field + "' must be a valid ISO-8601 instant", e);
        }
    }

    <T> T value(String field, Function<String, ParseResult<T>> parser) {
        return valid(field, parser.apply(text(field)));
    }

    /** El campo debe estar presente, pero admite `null`. */
    <T> Optional<T> nullableValue(String field, Function<String, ParseResult<T>> parser) {
        JsonNode value = node.get(field);
        if (value == null) {
            throw new MalformedEventException("Missing required field '" + prefix + field + "'");
        }
        if (value.isNull()) {
            return Optional.empty();
        }
        if (!value.isTextual()) {
            throw new MalformedEventException("Field '" + prefix + field + "' must be a string or null");
        }
        return Optional.of(valid(field, parser.apply(value.asText())));
    }

    /** `UUID.fromString` admite formas abreviadas que el contrato no permite. */
    static Optional<UUID> canonicalUuid(String raw) {
        return CANONICAL_UUID.matcher(raw).matches() ? Optional.of(UUID.fromString(raw)) : Optional.empty();
    }

    private <T> T valid(String field, ParseResult<T> result) {
        return switch (result) {
            case ParseResult.Valid<T>(T value) -> value;
            case ParseResult.Invalid<T>(String reason) ->
                    throw new MalformedEventException("Invalid field '" + prefix + field + "': " + reason);
        };
    }
}
