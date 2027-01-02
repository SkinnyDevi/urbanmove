package com.urbanmove.identity.infrastructure.in.http.parsing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.identity.architecture.model.ParseResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Cuerpo JSON de una petición; cada lectura anota en `errors` lo que no cumple el contrato.
 *
 * <p>No es un record: su `toString` mostraría la contraseña que llega en el cuerpo.
 */
final class JsonBody {

    private final ObjectNode root;
    private final FieldErrors errors;

    private JsonBody(ObjectNode root, FieldErrors errors) {
        this.root = root;
        this.errors = errors;
    }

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

    <T> Optional<T> requiredText(String field, Function<String, ParseResult<T>> parser) {
        return required(field).flatMap(node -> {
            if (!node.isTextual()) {
                errors.add(field, "must be a string");
                return Optional.empty();
            }
            return errors.collect(parser.apply(node.asText()), field);
        });
    }

    /** Un elemento que no es texto queda como {@code null}, para informar del error en su posición. */
    Optional<List<String>> requiredTexts(String field) {
        return required(field).flatMap(node -> {
            if (!node.isArray()) {
                errors.add(field, "must be an array of strings");
                return Optional.empty();
            }
            List<String> texts = new ArrayList<>(node.size());
            node.forEach(element -> texts.add(element.isTextual() ? element.asText() : null));
            return Optional.of(texts);
        });
    }

    private Optional<JsonNode> required(String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            errors.add(field, "is required");
            return Optional.empty();
        }
        return Optional.of(node);
    }

    private void rejectFieldsOutside(Set<String> allowedFields) {
        root.fieldNames().forEachRemaining(field -> {
            if (!allowedFields.contains(field)) {
                errors.add(field, "unknown field");
            }
        });
    }
}
