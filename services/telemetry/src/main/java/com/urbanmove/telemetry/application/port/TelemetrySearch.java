package com.urbanmove.telemetry.application.port;

/** Puerto de búsqueda de vehículos de una zona, por batería. */
public interface TelemetrySearch {
    TelemetryPage search(TelemetryQuery query);
}
