package com.urbanmove.relocationengine.infrastructure.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Serializes {@link DemandHotspotEvent} into the immutable AsyncAPI envelope JSON format. */
public final class EventEnvelopeSerializer {

    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper objectMapper;

    public EventEnvelopeSerializer(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    /** Produces the UTF-8 JSON representation conforming to {@code DemandHotspotDetected.message.schema.json}. */
    public String serialize(DemandHotspotEvent event) {
        Objects.requireNonNull(event, "event");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", event.eventId());
        envelope.put("timestamp", UTC_ISO_MILLIS.format(event.timestamp()));
        envelope.put("source", event.source());
        envelope.put("eventType", event.eventType());
        envelope.put("schemaVersion", event.schemaVersion());
        envelope.put("correlationId", event.correlationId());
        envelope.put("payload", toPayload(event.proposal()));

        try {
            return objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException jsonException) {
            throw new IllegalStateException("Failed to serialize DemandHotspotDetected event", jsonException);
        }
    }

    private static Map<String, Object> toPayload(RelocationProposal proposal) {
        Map<String, Object> timeSlot = new LinkedHashMap<>();
        timeSlot.put("start", UTC_ISO_MILLIS.format(proposal.timeSlot().start()));
        timeSlot.put("end", UTC_ISO_MILLIS.format(proposal.timeSlot().end()));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("zoneId", proposal.targetZoneId().value());
        payload.put("vehicleType", proposal.vehicleType().name());
        payload.put("timeSlot", timeSlot);
        payload.put("availableVehicles", proposal.availableVehicles());
        payload.put("demandSignals", proposal.demandSignals());
        payload.put("strategy", proposal.strategy().name());
        payload.put("suggestedSourceZoneId", proposal.suggestedSourceZoneId().value());
        payload.put("suggestedQuantity", proposal.suggestedQuantity());
        return payload;
    }
}
