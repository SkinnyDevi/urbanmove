package com.urbanmove.identity.infrastructure.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.account.lifecycle.DomainEvent;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Serializa eventos de dominio de identity en el envelope JSON común (AGENTS.md 3.2). */
public final class EventEnvelopes {

    public static final String SOURCE = "urbanmove.identity";
    public static final String SCHEMA_VERSION = "1.0.0";

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper json;

    public EventEnvelopes(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    public static String timestamp(Instant instant) {
        return TIMESTAMP.format(instant);
    }

    public static String eventType(DomainEvent event) {
        return switch (event) {
            case DomainEvent.UserRegistered _ -> "UserRegistered";
        };
    }

    public String toJson(EventDispatcher.OutgoingEvent outgoing) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", outgoing.eventId().toString());
        envelope.put("timestamp", timestamp(outgoing.event().occurredAt()));
        envelope.put("source", SOURCE);
        envelope.put("eventType", eventType(outgoing.event()));
        envelope.put("schemaVersion", SCHEMA_VERSION);
        envelope.put("correlationId", outgoing.correlationId().toString());
        envelope.put("payload", payload(outgoing.event()));
        try {
            return json.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize event " + outgoing.eventId(), e);
        }
    }

    private static Map<String, Object> payload(DomainEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (event) {
            case DomainEvent.UserRegistered registered -> {
                payload.put("userId", registered.userId().value());
                payload.put("email", registered.email().value());
                payload.put("fullName", registered.fullName().value());
                payload.put("role", registered.role().value());
            }
        }
        return payload;
    }
}
