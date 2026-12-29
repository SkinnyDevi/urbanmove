package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import java.util.UUID;

/** Cuerpo de un error en una petición concreta; `instance` falta si su ruta era ilegible. */
record ProblemBody(Problem problem, Optional<String> instance, UUID correlationId) {

    static final String CONTENT_TYPE = "application/problem+json";

    ObjectNode toJson() {
        ObjectNode body = JsonNodeFactory.instance.objectNode()
                .put("type", problem.type())
                .put("title", problem.title())
                .put("status", problem.status().getCode())
                .put("detail", problem.detail());
        instance.ifPresent(path -> body.put("instance", path));
        body.put("correlationId", correlationId.toString());
        return body.setAll(problem.extensions());
    }
}
