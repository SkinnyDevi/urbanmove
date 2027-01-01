package com.urbanmove.reservations.infrastructure.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Serializa eventos de dominio de reservations en el envelope JSON común (AGENTS.md 3.2). */
public final class EventEnvelopes {

    public static final String SOURCE = "urbanmove.reservations";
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
            case DomainEvent.VehicleReserved _ -> "VehicleReserved";
            case DomainEvent.ReservationCancelled _ -> "ReservationCancelled";
            case DomainEvent.ReservationExpired _ -> "ReservationExpired";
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
            case DomainEvent.VehicleReserved reserved -> {
                payload.put("reservationId", reserved.details().reservationId().value());
                payload.put("vehicleId", reserved.details().vehicleId().value());
                payload.put("vehicleType", reserved.details().vehicleType().name());
                payload.put("userId", reserved.details().userId().value());
                payload.put("zoneId", reserved.details().zoneId().value());
                payload.put("expiresAt", timestamp(reserved.details().window().expiresAt()));
            }
            case DomainEvent.ReservationCancelled cancelled -> {
                payload.put("reservationId", cancelled.details().reservationId().value());
                payload.put("vehicleId", cancelled.details().vehicleId().value());
                payload.put("vehicleType", cancelled.details().vehicleType().name());
                payload.put("userId", cancelled.details().userId().value());
                payload.put("zoneId", cancelled.details().zoneId().value());
                cancelled.reason().ifPresent(r -> payload.put("reason", r.value()));
            }
            case DomainEvent.ReservationExpired expired -> {
                payload.put("reservationId", expired.details().reservationId().value());
                payload.put("vehicleId", expired.details().vehicleId().value());
                payload.put("vehicleType", expired.details().vehicleType().name());
                payload.put("userId", expired.details().userId().value());
                payload.put("zoneId", expired.details().zoneId().value());
                payload.put("reservedAt", timestamp(expired.details().window().reservedAt()));
                payload.put("expiredAt", timestamp(expired.expiredAt()));
            }
        }
        return payload;
    }
}
