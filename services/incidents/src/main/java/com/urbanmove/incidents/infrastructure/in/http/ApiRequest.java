package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.infrastructure.http.CanonicalUuid;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Petición de alguien ya autenticado, con sus datos sin validar todavía. */
record ApiRequest(Context ctx) {

    static final String CALLER = Caller.class.getName();

    Caller caller() {
        return ctx.attribute(CALLER);
    }

    UUID correlationId() {
        return CorrelationFilter.correlationIdOf(ctx.req());
    }

    Parsed<UUID> idempotencyKey() {
        String name = "Idempotency-Key";
        return new Parameter(name, Collections.list(ctx.req().getHeaders(name)))
                .required(CanonicalUuid::parse)
                .then(key -> new Parsed.Valid<>(key.value()));
    }

    Parsed<IncidentId> incidentId() {
        String name = "incidentId";
        return new Parameter(name, List.of(ctx.pathParam(name))).required(IncidentId::parse);
    }

    Parsed<JsonFields> body() {
        return JsonFields.read(ctx.bodyAsBytes());
    }

    QueryParameters query() {
        return new QueryParameters(ctx.queryParamMap());
    }
}
