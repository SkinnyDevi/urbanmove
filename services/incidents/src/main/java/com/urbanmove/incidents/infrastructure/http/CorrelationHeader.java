package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.Optional;
import java.util.UUID;

/** Cabecera `X-Correlation-Id` de una petición entrante, si llegó. */
public record CorrelationHeader(Optional<String> received) {

    public static final String NAME = "X-Correlation-Id";

    /** El UUID recibido o, si falta o no es válido, uno nuevo. */
    public UUID validOrNew() {
        return switch (received.map(CanonicalUuid::parse).orElseGet(() -> new ParseResult.Invalid<>("missing"))) {
            case ParseResult.Valid<CanonicalUuid>(var correlationId) -> correlationId.value();
            case ParseResult.Invalid<CanonicalUuid> ignored -> UUID.randomUUID();
        };
    }
}
