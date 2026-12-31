package com.urbanmove.rides.infrastructure.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.rides.architecture.model.ride.lifecycle.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideCompletion;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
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
        return switch (event) {
            case DomainEvent.RideStarted started -> startedPayload(started.details());
            case DomainEvent.RideFinished finished -> finishedPayload(finished.details(), finished.completion());
        };
    }

    private ObjectNode startedPayload(RideDetails details) {
        ObjectNode node = vehicleAndUser(details);
        if (details.reservationId().isPresent()) {
            node.put("reservationId", details.reservationId().get().value());
        } else {
            node.putNull("reservationId");
        }
        node.put("originZoneId", details.originZoneId().value());
        node.put("startedAt", format(details.startedAt()));
        return node;
    }

    private ObjectNode finishedPayload(RideDetails details, RideCompletion completion) {
        ObjectNode node = vehicleAndUser(details);
        node.put("originZoneId", details.originZoneId().value());
        node.put("destinationZoneId", completion.destinationZoneId().value());
        node.put("startedAt", format(details.startedAt()));
        node.put("finishedAt", format(completion.finishedAt()));
        node.put("durationSeconds", completion.durationSeconds());
        completion.distanceKm().ifPresent(d -> node.put("distanceKm", d.value()));
        node.set("preliminaryCost", cost(completion.preliminaryCost()));
        return node;
    }

    private ObjectNode vehicleAndUser(RideDetails details) {
        ObjectNode node = json.createObjectNode();
        node.put("rideId", details.rideId().value());
        node.put("vehicleId", details.vehicleId().value());
        node.put("vehicleType", details.vehicleType().name());
        node.put("userId", details.userId().value());
        return node;
    }

    private ObjectNode cost(Money money) {
        ObjectNode node = json.createObjectNode();
        node.put("amount", money.amount());
        node.put("currency", money.currency());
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
            String eventId, String eventType, String correlationId, String createdAt, String envelopeJson) {}
}
