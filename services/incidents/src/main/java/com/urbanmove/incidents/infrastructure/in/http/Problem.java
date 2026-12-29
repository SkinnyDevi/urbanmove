package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Error en formato RFC 7807; `extensions` son los campos propios de su tipo. */
record Problem(
        String type, String title, HttpStatus status, String detail, ObjectNode extensions, Map<String, String> headers)
        implements Answer {

    static Problem validation(List<FieldError> errors) {
        ObjectNode extensions = JsonNodeFactory.instance.objectNode();
        for (FieldError error : errors) {
            extensions.withArray("errors").addObject()
                    .put("field", error.field())
                    .put("message", error.message());
        }
        return of(HttpStatus.BAD_REQUEST, "validation", "Validation error", "Request validation failed.")
                .extendedWith(extensions);
    }

    static Problem unauthorized() {
        return of(HttpStatus.UNAUTHORIZED, "unauthorized", "Unauthorized", "The bearer token is missing or invalid.");
    }

    static Problem forbidden() {
        return of(
                HttpStatus.FORBIDDEN, "forbidden", "Forbidden", "The caller is not allowed to perform this operation.");
    }

    static Problem notFound(String detail) {
        return of(HttpStatus.NOT_FOUND, "not-found", "Not found", detail);
    }

    static Problem incidentNotFound(IncidentId incidentId) {
        return notFound("Incident " + incidentId.value() + " was not found.");
    }

    static Problem invalidTransition(String detail, String currentState, String action) {
        return of(HttpStatus.CONFLICT, "invalid-state-transition", "Invalid state transition", detail)
                .extendedWith(JsonNodeFactory.instance.objectNode()
                        .put("currentState", currentState)
                        .put("action", action));
    }

    static Problem concurrentUpdate(IncidentId incidentId) {
        return of(HttpStatus.CONFLICT, "concurrent-update", "Concurrent update",
                "Incident " + incidentId.value() + " was modified concurrently; reload and retry.");
    }

    static Problem idempotencyKeyReused(String detail) {
        return of(HttpStatus.CONFLICT, "idempotency-key-reused", "Idempotency key reused", detail);
    }

    static Problem dependencyUnavailable(String detail) {
        return of(HttpStatus.SERVICE_UNAVAILABLE, "dependency-unavailable", "Dependency unavailable", detail);
    }

    static Problem internal() {
        return of(HttpStatus.INTERNAL_SERVER_ERROR, "internal", "Internal error", "An unexpected error occurred.");
    }

    /** Error del protocolo HTTP: su tipo es el nombre del estado. */
    static Problem protocol(HttpStatus status) {
        if (status == HttpStatus.INTERNAL_SERVER_ERROR) {
            return internal();
        }
        String name = status.name().toLowerCase(Locale.ROOT);
        String words = name.replace('_', ' ');
        String title = words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
        return of(status, name.replace('_', '-'), title, "The request could not be processed: " + words + ".");
    }

    private Problem extendedWith(ObjectNode newExtensions) {
        return new Problem(type, title, status, detail, newExtensions, headers);
    }

    Problem withHeader(String name, String value) {
        return new Problem(type, title, status, detail, extensions, Map.of(name, value));
    }

    private static Problem of(HttpStatus status, String type, String title, String detail) {
        return new Problem(
                "/problems/" + type, title, status, detail, JsonNodeFactory.instance.objectNode(), Map.of());
    }
}
