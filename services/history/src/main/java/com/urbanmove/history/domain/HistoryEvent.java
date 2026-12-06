package com.urbanmove.history.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Proyección histórica inmutable de un evento de dominio. */
public record HistoryEvent(
        UUID eventId,
        Instant timestamp,
        String source,
        HistoryEventType eventType,
        String schemaVersion,
        UUID correlationId,
        VehicleId vehicleId,
        List<VehicleId> indexedVehicleIds,
        UserId userId,
        ZoneRef zoneRef,
        Instant recordedAt,
        String payloadJson) {

    public HistoryEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(schemaVersion, "schemaVersion");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(zoneRef, "zoneRef");
        Objects.requireNonNull(recordedAt, "recordedAt");
        Objects.requireNonNull(payloadJson, "payloadJson");
		
        indexedVehicleIds = indexedVehicleIds == null ? List.of() : List.copyOf(indexedVehicleIds);
    }
}
