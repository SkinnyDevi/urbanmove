package com.urbanmove.incidents.architecture.model.incident.type;

import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import java.time.Instant;

/** Tipos sin nada que reparar. */
public enum WithoutOrder implements IncidentType {
    MISSING_VEHICLE;

    @Override
    public MaintenanceRelay initialRelay(Instant reportedAt) {
        return new NotApplicable();
    }
}
