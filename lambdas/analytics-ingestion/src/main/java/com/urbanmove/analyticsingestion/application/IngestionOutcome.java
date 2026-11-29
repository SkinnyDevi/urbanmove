package com.urbanmove.analyticsingestion.application;

/** Resultado de negocio de procesar un mensaje en analytics-ingestion. */
public enum IngestionOutcome {
    INGESTED,
    DUPLICATE_IGNORED,
    INVALID_CONTRACT,
    MALFORMED_JSON
}
