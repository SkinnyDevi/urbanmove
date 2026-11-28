package com.urbanmove.telemetrysim.application.port;

import com.urbanmove.telemetrysim.domain.ObservedVehicle;
import java.util.Map;
import java.util.Set;

/** Lo que telemetry sabe de cada vehículo de las zonas pedidas (zona, batería, km, último taller). */
public interface FleetObserver {
    Map<String, ObservedVehicle> observe(Set<String> zoneIds);
}
