package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.UUID;

/** Envelope común obligatorio de todo evento de dominio (AGENTS.md 3.2). */
public record EventEnvelope(
        UUID eventId,
        Instant timestamp,
        String source,
        String eventType,
        String schemaVersion,
        String correlationId,
        ObjectNode payload) {

    public static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private static final String SOURCE_PREFIX = "urbanmove.";

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(timestamp, "timestamp");
        requireText(source, "source");
        requireText(eventType, "eventType");
        requireText(schemaVersion, "schemaVersion");
        requireText(correlationId, "correlationId");
        Objects.requireNonNull(payload, "payload");
        payload = payload.deepCopy();
    }

    public String serviceName() {
        return source.startsWith(SOURCE_PREFIX) ? source.substring(SOURCE_PREFIX.length()) : source;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
