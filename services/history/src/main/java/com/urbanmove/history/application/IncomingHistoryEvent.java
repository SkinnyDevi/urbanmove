package com.urbanmove.history.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneRef;

/** Evento traducido del bus listo para registrarse en history. */
public record IncomingHistoryEvent(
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
        String payloadJson) {
}
