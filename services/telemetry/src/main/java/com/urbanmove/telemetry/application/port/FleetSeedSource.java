package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.application.TelemetryEvent;
import java.util.List;

/** De dónde sale la flota inicial del entorno local. */
public interface FleetSeedSource {
    List<TelemetryEvent.Purchased> load();
}
