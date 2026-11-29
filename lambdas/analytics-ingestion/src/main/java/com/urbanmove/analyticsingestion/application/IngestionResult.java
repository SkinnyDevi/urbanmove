package com.urbanmove.analyticsingestion.application;

import java.util.List;
import java.util.Objects;

/** Resultado de la ejecución de IngestEventUseCase, incluyendo correlationId y errores de validación. */
public record IngestionResult(
        IngestionOutcome outcome,
        String correlationId,
        List<String> errors) {

    public IngestionResult {
        Objects.requireNonNull(outcome, "outcome");
        errors = errors == null ? List.of() : List.copyOf(errors);
    }
}
