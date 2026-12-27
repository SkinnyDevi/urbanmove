package com.urbanmove.rides.infrastructure.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.rides.architecture.model.ride.DomainEvent;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/** Serializa eventos de dominio de `rides` al envelope JSON cerrado de `docs/contracts/asyncapi/asyncapi.yaml`. */
public final class EventEnvelopes {

    public static final String SOURCE = "urbanmove.rides";
    public static final String SCHEMA_VERSION = "1.0.0";

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper json;

    public EventEnvelopes(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    public SerializedEvent serialize(EventDispatcher.OutgoingEvent outgoing) {
        Objects.requireNonNull(outgoing, "outgoing");
        DomainEvent event = outgoing.event();
        String eventType = eventType(event);

        ObjectNode envelope = json.createObjectNode();
        envelope.put("eventId", outgoing.eventId().toString());
        envelope.put("timestamp", format(event.occurredAt()));
        envelope.put("source", SOURCE);
        envelope.put("eventType", eventType);
        envelope.put("schemaVersion", SCHEMA_VERSION);
        envelope.put("correlationId", outgoing.correlationId().toString());
        envelope.set("payload", payload(event));

        try {
            return new SerializedEvent(
                    outgoing.eventId().toString(),
                    eventType,
                    outgoing.correlationId().toString(),
                    format(event.occurredAt()),
                    json.writeValueAsString(envelope));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize event envelope for " + eventType, e);
        }
    }

    private ObjectNode payload(DomainEvent event) {
        ObjectNode node = json.createObjectNode();
        switch (event) {
            case DomainEvent.RideStarted started -> {
                node.put("rideId", started.rideId().value());
                node.put("vehicleId", started.vehicleId().value());
                node.put("vehicleType", started.vehicleType().name());
                node.put("userId", started.userId().value());
                if (started.reservationId().isPresent()) {
                    node.put("reservationId", started.reservationId().get().value());
                } else {
                    node.putNull("reservationId");
                }
                node.put("originZoneId", started.originZoneId().value());
                node.put("startedAt", format(started.startedAt()));
            }
            case DomainEvent.RideFinished finished -> {
                node.put("rideId", finished.rideId().value());
                node.put("vehicleId", finished.vehicleId().value());
                node.put("vehicleType", finished.vehicleType().name());
                node.put("userId", finished.userId().value());
                node.put("originZoneId", finished.originZoneId().value());
                node.put("destinationZoneId", finished.destinationZoneId().value());
                node.put("startedAt", format(finished.startedAt()));
                node.put("finishedAt", format(finished.finishedAt()));
                node.put("durationSeconds", finished.durationSeconds());
                finished.distanceKm().ifPresent(d -> node.put("distanceKm", d.value()));
                ObjectNode cost = json.createObjectNode();
                cost.put("amount", finished.preliminaryCost().amount());
                cost.put("currency", finished.preliminaryCost().currency());
                node.set("preliminaryCost", cost);
            }
        }
        return node;
    }

    private static String eventType(DomainEvent event) {
        return switch (event) {
            case DomainEvent.RideStarted ignored -> "RideStarted";
            case DomainEvent.RideFinished ignored -> "RideFinished";
        };
    }

    private static String format(Instant instant) {
        return FIXED_UTC.format(instant);
    }

    public record SerializedEvent(
            String eventId, String eventType, String correlationId, String createdAt, String envelopeJson) {
    }
}
