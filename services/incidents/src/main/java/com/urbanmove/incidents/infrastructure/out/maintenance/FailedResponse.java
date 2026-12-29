package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.infrastructure.http.HttpReply;
import com.urbanmove.incidents.infrastructure.http.JsonObject;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/** Respuesta de `maintenance` que no trae lo que se le pidió. */
record FailedResponse(HttpReply.Received reply) {

    static final int CONFLICT = 409;
    private static final int FIRST_CLIENT_ERROR = 400;

    MaintenanceFailure toFailure() {
        if (reply.isServerError()) {
            return new MaintenanceFailure.ServerFailure();
        }
        if (reply.isOverload()) {
            return new MaintenanceFailure.Overloaded();
        }
        if (reply.isRequestTimeout()) {
            return new MaintenanceFailure.Unreachable();
        }
        return isUnreadable() ? new MaintenanceFailure.UnreadableReply() : refused();
    }

    private boolean isUnreadable() {
        return reply.status() < FIRST_CLIENT_ERROR || (reply.status() == CONFLICT && problemType().isEmpty());
    }

    /** Identificador RFC 7807 del error, si la respuesta trae uno legible. */
    Optional<String> problemType() {
        return JsonObject.parse(reply.body()).flatMap(problem -> problem.value("type", FailedResponse::uriReference));
    }

    /** Lo lee el usuario que reportó la incidencia, así que solo lleva el estado HTTP y el tipo de error. */
    private MaintenanceFailure refused() {
        String detail = problemType().map(type -> reply.summary() + " " + type).orElseGet(reply::summary);
        return new MaintenanceFailure.Refused(detail);
    }

    private static ParseResult<String> uriReference(String raw) {
        try {
            String reference = new URI(raw).toString();
            return reference.isEmpty()
                    ? new ParseResult.Invalid<>("must not be empty")
                    : new ParseResult.Valid<>(reference);
        } catch (URISyntaxException invalid) {
            return new ParseResult.Invalid<>("must be a URI reference");
        }
    }
}
