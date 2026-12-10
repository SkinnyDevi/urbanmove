package com.urbanmove.datamartsbuilder.architecture.model.common;

import java.time.Instant;

/** Sobre común obligatorio de todos los eventos del catálogo oficial (AGENTS.md §3.2). */
public record EventEnvelope(
        String eventId,
        Instant timestamp,
        String source,
        String eventType,
        String schemaVersion,
        String correlationId) {

    public EventEnvelope {
        requireText(eventId, "eventId");
        if (timestamp == null) {
            throw new IllegalArgumentException("timestamp must not be null");
        }
		
        requireText(source, "source");
        requireText(eventType, "eventType");
        requireText(schemaVersion, "schemaVersion");
        requireText(correlationId, "correlationId");
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
