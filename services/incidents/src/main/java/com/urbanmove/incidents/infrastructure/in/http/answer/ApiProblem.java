package com.urbanmove.incidents.infrastructure.in.http.answer;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed.FieldError;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Error en formato RFC 7807; `extensions` son los campos propios de su tipo. */
public record ApiProblem(
        String type, String title, HttpStatus status, String detail, ObjectNode extensions, Map<String, String> headers)
        implements Answer {

    public static final String CONTENT_TYPE = "application/problem+json";

    public static ApiProblem validation(List<FieldError> errors) {
        ObjectNode extensions = JsonNodeFactory.instance.objectNode();
        for (FieldError error : errors) {
            extensions.withArray("errors").addObject()
                    .put("field", error.field())
                    .put("message", error.message());
        }
        return of(HttpStatus.BAD_REQUEST, "validation", "Validation error", "Request validation failed.")
                .extendedWith(extensions);
    }

    public static ApiProblem unauthorized() {
        return of(HttpStatus.UNAUTHORIZED, "unauthorized", "Unauthorized", "The bearer token is missing or invalid.");
    }

    public static ApiProblem forbidden() {
        return of(
                HttpStatus.FORBIDDEN, "forbidden", "Forbidden", "The caller is not allowed to perform this operation.");
    }

    public static ApiProblem notFound(String detail) {
        return of(HttpStatus.NOT_FOUND, "not-found", "Not found", detail);
    }

    public static ApiProblem incidentNotFound(IncidentId incidentId) {
        return notFound("Incident " + incidentId.value() + " was not found.");
    }

    public static ApiProblem invalidTransition(String detail, String currentState, String action) {
        return of(HttpStatus.CONFLICT, "invalid-state-transition", "Invalid state transition", detail)
                .extendedWith(JsonNodeFactory.instance.objectNode()
                        .put("currentState", currentState)
                        .put("action", action));
    }

    public static ApiProblem concurrentUpdate(IncidentId incidentId) {
        return of(HttpStatus.CONFLICT, "concurrent-update", "Concurrent update",
                "Incident " + incidentId.value() + " was modified concurrently; reload and retry.");
    }

    public static ApiProblem idempotencyKeyReused(String detail) {
        return of(HttpStatus.CONFLICT, "idempotency-key-reused", "Idempotency key reused", detail);
    }

    public static ApiProblem dependencyUnavailable(String detail) {
        return of(HttpStatus.SERVICE_UNAVAILABLE, "dependency-unavailable", "Dependency unavailable", detail);
    }

    public static ApiProblem internal() {
        return of(HttpStatus.INTERNAL_SERVER_ERROR, "internal", "Internal error", "An unexpected error occurred.");
    }

    /** Error del protocolo HTTP: su tipo es el nombre del estado. */
    public static ApiProblem protocol(HttpStatus status) {
        if (status == HttpStatus.INTERNAL_SERVER_ERROR) {
            return internal();
        }
        String name = status.name().toLowerCase(Locale.ROOT);
        String words = name.replace('_', ' ');
        String title = words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
        return of(status, name.replace('_', '-'), title, "The request could not be processed: " + words + ".");
    }

    public ApiProblem withHeader(String name, String value) {
        return new ApiProblem(type, title, status, detail, extensions, Map.of(name, value));
    }

    /** Cuerpo del error en una petición concreta; `instance` falta si su ruta era ilegible. */
    public ObjectNode toJson(Optional<String> instance, UUID correlationId) {
        ObjectNode body = JsonNodeFactory.instance.objectNode()
                .put("type", type)
                .put("title", title)
                .put("status", status.getCode())
                .put("detail", detail);
        instance.ifPresent(path -> body.put("instance", path));
        body.put("correlationId", correlationId.toString());
        return body.setAll(extensions);
    }

    private ApiProblem extendedWith(ObjectNode newExtensions) {
        return new ApiProblem(type, title, status, detail, newExtensions, headers);
    }

    private static ApiProblem of(HttpStatus status, String type, String title, String detail) {
        return new ApiProblem(
                "/problems/" + type, title, status, detail, JsonNodeFactory.instance.objectNode(), Map.of());
    }
}
