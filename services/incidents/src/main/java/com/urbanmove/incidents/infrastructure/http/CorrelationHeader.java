package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.Optional;
import java.util.UUID;

/** Cabecera `X-Correlation-Id` de una petición entrante, si llegó. */
public record CorrelationHeader(Optional<String> received) {

    public static final String NAME = "X-Correlation-Id";

    /** El UUID recibido o, si falta o no es válido, uno nuevo. */
    public UUID validOrNew() {
        return switch (received.map(CanonicalUuid::parse).orElseGet(() -> new Invalid<>("missing"))) {
            case Valid<CanonicalUuid>(var correlationId) -> correlationId.value();
            case Invalid<CanonicalUuid> ignored -> UUID.randomUUID();
        };
    }
}
