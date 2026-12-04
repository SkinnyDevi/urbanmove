package com.urbanmove.history.domain;

import java.time.Instant;
import java.util.List;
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
}
