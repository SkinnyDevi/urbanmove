package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.application.EventMetadata;
import com.urbanmove.telemetry.application.EventOutcome;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.List;

/** Escritura de lo que provoca un evento del bus, junto con la marca de evento procesado. */
public interface TelemetryEventWriter {
    void apply(List<VehicleChange> changes, EventMetadata event);

    void markProcessed(EventMetadata event, EventOutcome outcome);

    boolean registerIfAbsent(VehicleTelemetry vehicle);
}
