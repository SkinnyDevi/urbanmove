package com.urbanmove.incidents.architecture.model.incident.type;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceReason;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import java.time.Instant;

/** Tipos que abren una orden de mantenimiento. */
public enum WithOrder implements IncidentType {
    BREAKDOWN(MaintenanceReason.BREAKDOWN),
    LOCK_ISSUE(MaintenanceReason.BREAKDOWN),
    VANDALISM(MaintenanceReason.VANDALISM);

    private final MaintenanceReason reason;

    WithOrder(MaintenanceReason reason) {
        this.reason = reason;
    }

    public MaintenanceReason reason() {
        return reason;
    }

    @Override
    public MaintenanceRelay initialRelay(Instant reportedAt) {
        return new Queued(reportedAt);
    }
}
