package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.domain.ZoneId;
import java.util.Objects;

/** Filtros de GET /telemetry/vehicles; batteryBelow null significa sin filtro. */
public record TelemetryQuery(ZoneId zoneId, Integer batteryBelow, int limit, String cursor) {
    public static final int MAX_LIMIT = 200;
    public static final int DEFAULT_LIMIT = 50;

    public TelemetryQuery {
        Objects.requireNonNull(zoneId, "zoneId");
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        if (batteryBelow != null && (batteryBelow < 1 || batteryBelow > 101)) {
            throw new IllegalArgumentException("batteryBelow must be between 1 and 101");
        }
    }
}
