package com.urbanmove.incidents.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;

/** Comprueba cabeceras, tipo de contenido y cuerpo de una respuesta real contra la declarada. */
record ResponseCheck(ApiResponse declared, HttpResponse<String> response) {

    void run() {
        var content = declared.getContent().entrySet().iterator().next();
        assertEquals(1, declared.getContent().size());
        assertEquals(Optional.of(content.getKey()), response.headers().firstValue("Content-Type"));
        JsonSchemas.assertValid(
                "Response " + response.statusCode(),
                content.getValue().getSchema(),
                ServiceContract.json(response.body()));
        Optional.ofNullable(declared.getHeaders()).orElse(Map.of()).forEach(this::checkHeader);
    }

    private void checkHeader(String name, Header header) {
        Optional<String> value = response.headers().firstValue(name);
        boolean optional = Boolean.FALSE.equals(header.getRequired());
        assertTrue(value.isPresent() || optional, "Missing header " + name);
        value.ifPresent(text -> JsonSchemas.assertValid(name, header.getSchema(), valueOf(header.getSchema(), text)));
    }

    private static JsonNode valueOf(Schema<?> schema, String text) {
        boolean integer = "integer".equals(schema.getType())
                || Optional.ofNullable(schema.getTypes()).filter(types -> types.contains("integer")).isPresent();
        return integer ? IntNode.valueOf(Integer.parseInt(text)) : TextNode.valueOf(text);
    }
}
