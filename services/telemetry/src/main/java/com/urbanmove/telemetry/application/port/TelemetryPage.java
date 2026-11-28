package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.List;

/** Página de resultados con el cursor de la siguiente. */
public record TelemetryPage(List<VehicleTelemetry> items, String nextCursor) {
    public TelemetryPage {
        items = List.copyOf(items);
    }
}
