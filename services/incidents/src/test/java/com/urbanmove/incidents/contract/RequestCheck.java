package com.urbanmove.incidents.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.parameters.Parameter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Comprueba una petición recibida contra la operación del contrato a la que va dirigida. */
record RequestCheck(Operation operation, ReceivedRequest request) {

    void run() {
        assertEquals(1, request.header("Authorization").size(), "Authorization");
        assertTrue(request.header("Authorization").getFirst().startsWith("Bearer "), "Bearer token");
        assertTrue(parameters("query").keySet().containsAll(query().keySet()), "Undeclared query in " + request.uri());
        parameters("query").forEach((name, parameter) -> check(parameter, Optional.ofNullable(query().get(name))));
        parameters("header").forEach((name, parameter) ->
                check(parameter, request.header(name).stream().findFirst()));
        checkBody();
    }

    private void checkBody() {
        if (operation.getRequestBody() == null) {
            assertEquals("", request.body());
            return;
        }
        assertEquals(List.of("application/json"), request.header("Content-Type"));
        JsonSchemas.assertValid(
                "Request body",
                operation.getRequestBody().getContent().get("application/json").getSchema(),
                ServiceContract.json(request.body()));
    }

    private static void check(Parameter parameter, Optional<String> value) {
        assertTrue(value.isPresent() || !parameter.getRequired(), parameter.getName() + " is required");
        value.ifPresent(text ->
                JsonSchemas.assertValid(parameter.getName(), parameter.getSchema(), valueOf(parameter, text)));
    }

    private static JsonNode valueOf(Parameter parameter, String text) {
        if (parameter.getSchema().getItems() == null) {
            return TextNode.valueOf(text);
        }
        ArrayNode values = JsonNodeFactory.instance.arrayNode();
        List.of(text.split(",")).forEach(values::add);
        return values;
    }

    private Map<String, Parameter> parameters(String location) {
        return operation.getParameters().stream()
                .filter(parameter -> parameter.getIn().equals(location))
                .collect(Collectors.toMap(Parameter::getName, parameter -> parameter));
    }

    private Map<String, String> query() {
        Map<String, String> query = new HashMap<>();
        for (String pair : Optional.ofNullable(request.uri().getQuery()).orElse("").split("&")) {
            if (!pair.isEmpty()) {
                query.put(pair.split("=")[0], pair.split("=")[1]);
            }
        }
        return query;
    }
}
