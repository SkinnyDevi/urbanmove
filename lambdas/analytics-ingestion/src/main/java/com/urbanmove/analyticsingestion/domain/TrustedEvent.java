package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Objects;

/** Evento validado, normalizado en UTC y con PII seudonimizada listo para trusted/. */
public record TrustedEvent(
        EventEnvelope envelope,
        Instant ingestedAt,
        boolean piiPseudonymized,
        ObjectNode payload) {

    public TrustedEvent {
        Objects.requireNonNull(envelope, "envelope");
        Objects.requireNonNull(ingestedAt, "ingestedAt");
        Objects.requireNonNull(payload, "payload");
        payload = payload.deepCopy();
    }

    public ObjectNode toJson(ObjectMapper mapper) {
        Objects.requireNonNull(mapper, "mapper");
        ObjectNode node = mapper.createObjectNode();
        node.put("eventId", envelope.eventId().toString());
        node.put("timestamp", EventEnvelope.UTC_ISO_MILLIS.format(envelope.timestamp()));
        node.put("source", envelope.source());
        node.put("eventType", envelope.eventType());
        node.put("schemaVersion", envelope.schemaVersion());
        node.put("correlationId", envelope.correlationId());
        node.put("ingestedAt", EventEnvelope.UTC_ISO_MILLIS.format(ingestedAt));
        node.put("piiPseudonymized", piiPseudonymized);
        node.set("payload", payload.deepCopy());
        return node;
    }
}
