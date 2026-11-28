package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.List;

/** Guarda una lectura aplicada y, si la hay, la alerta de batería en la bandeja de salida, a la vez. */
public interface ReadingWriter {
    void save(VehicleTelemetry vehicle, long expectedVersion, List<OutgoingEvent> events);
}
