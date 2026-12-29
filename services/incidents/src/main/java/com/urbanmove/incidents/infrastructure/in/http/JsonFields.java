package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.architecture.model.ParseResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;

/** Objeto JSON enviado por el cliente; `name` es el que lleva en los errores. */
record JsonFields(String name, JsonNode node) {

    private static final ObjectReader STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build()
            .reader();
    private static final String BODY = "body";

    static Parsed<JsonFields> read(byte[] body) {
        try {
            return of(BODY, STRICT.readTree(body));
        } catch (IOException malformed) {
            return Parsed.invalid(BODY, "must be one valid JSON object without repeated fields");
        }
    }

    static Parsed<JsonFields> of(String name, JsonNode node) {
        return node.isObject()
                ? new Parsed.Valid<>(new JsonFields(name, node))
                : Parsed.invalid(name, "must be a JSON object");
    }

    Parsed<JsonFields> onlyWith(String... accepted) {
        Iterator<String> sent = node.fieldNames();
        while (sent.hasNext()) {
            if (!List.of(accepted).contains(sent.next())) {
                return Parsed.invalid(name, "only accepts " + String.join(", ", accepted));
            }
        }
        return new Parsed.Valid<>(this);
    }

    /** Un surrogate suelto no es texto Unicode y se guardaría cambiado. */
    <T> Parsed<T> text(String field, Function<String, ParseResult<T>> parser) {
        JsonNode value = node.path(field);
        if (value.isMissingNode()) {
            return Parsed.invalid(field, "is required");
        }
        if (!value.isTextual()) {
            return Parsed.invalid(field, "must be a string");
        }
        return StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())
                ? Parsed.of(field, parser.apply(value.textValue()))
                : Parsed.invalid(field, "must be valid Unicode text");
    }

    /** Lee un objeto cuyo único campo es `field`. */
    <T> Parsed<T> onlyText(String field, Function<String, ParseResult<T>> parser) {
        Parsed<JsonFields> known = onlyWith(field);
        Parsed<T> value = text(field, parser);
        return known.errors().isEmpty() ? value : new Parsed.Invalid<>(Parsed.errorsOf(known, value));
    }
}
