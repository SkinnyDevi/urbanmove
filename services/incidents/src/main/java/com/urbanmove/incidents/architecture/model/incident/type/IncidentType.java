package com.urbanmove.incidents.architecture.model.incident.type;

import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import java.time.Instant;

/** Tipo de incidencia, separado según necesite o no una orden de `maintenance`. */
public sealed interface IncidentType
        permits WithOrder, WithoutOrder {

    String name();

    MaintenanceRelay initialRelay(Instant reportedAt);
}
