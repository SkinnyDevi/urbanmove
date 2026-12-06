package com.urbanmove.history.application.port;

import java.time.Instant;
import java.util.UUID;

import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;

/** Criterios de búsqueda y paginación sobre el historial. */
public record HistoryQuery(
        UserId userId,
        VehicleId vehicleId,
        ZoneId zoneId,
        HistoryEventType eventType,
        UUID correlationId,
        Instant from,
        Instant to,
        int limit,
        String cursor) {
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    public HistoryQuery {
        if (limit < 1 || limit > MAX_LIMIT) 
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        
        if (from != null && to != null && from.isAfter(to)) 
            throw new IllegalArgumentException("from must not be after to");
        
    }

    public static HistoryQuery forTimeline(HistoryEventType eventType, Instant from, Instant to, int limit, String cursor) {
        return new HistoryQuery(null, null, null, eventType, null, from, to, limit, cursor);
    }
}
