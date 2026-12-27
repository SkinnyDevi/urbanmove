package com.urbanmove.relocationengine.architecture.model.relocation;

import java.time.Instant;

/** Immutable AsyncAPI domain event envelope carrying a {@code DemandHotspotDetected} proposal. */
public record DemandHotspotEvent(
        String eventId,
        Instant timestamp,
        String source,
        String eventType,
        String schemaVersion,
        String correlationId,
        RelocationProposal proposal) {

    public static final String SOURCE = "urbanmove.relocation-engine";
    public static final String EVENT_TYPE = "DemandHotspotDetected";
    public static final String SCHEMA_VERSION = "1.0.0";

    public DemandHotspotEvent {
        requireText(eventId, "eventId");
        if (timestamp == null)
            throw new IllegalArgumentException("timestamp must not be null");
        requireText(source, "source");
        requireText(eventType, "eventType");
        requireText(schemaVersion, "schemaVersion");
        requireText(correlationId, "correlationId");
        if (proposal == null)
            throw new IllegalArgumentException("proposal must not be null");
    }

    /** Wraps a relocation proposal in the standard {@code DemandHotspotDetected} event envelope. */
    public static DemandHotspotEvent fromProposal(
            String eventId,
            Instant timestamp,
            String correlationId,
            RelocationProposal proposal) {
        return new DemandHotspotEvent(
                eventId,
                timestamp,
                SOURCE,
                EVENT_TYPE,
                SCHEMA_VERSION,
                correlationId,
                proposal);
    }

    private static void requireText(String value, String fieldName) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(fieldName + " must not be blank");
    }
}
