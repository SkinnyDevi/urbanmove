package com.urbanmove.datamartsbuilder.architecture.model.common;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Evento validado de la capa trusted/ con sobre, metadatos de ingesta y payload como mapa puro. */
public record TrustedEvent(
        EventEnvelope envelope,
        Instant ingestedAt,
        boolean piiPseudonymized,
        Map<String, Object> payload) {

    public TrustedEvent {
        if (envelope == null) {
            throw new IllegalArgumentException("envelope must not be null");
        }

        if (ingestedAt == null) {
            throw new IllegalArgumentException("ingestedAt must not be null");
        }

        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
		
        payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    public String eventId() {
        return envelope.eventId();
    }

    public Instant timestamp() {
        return envelope.timestamp();
    }

    public String eventType() {
        return envelope.eventType();
    }

    public String correlationId() {
        return envelope.correlationId();
    }
}
