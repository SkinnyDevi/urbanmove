package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import java.time.Instant;

/** Incidencia cerrada como rechazada, atendida o no (terminal). */
public record Rejected(
        IncidentReport report,
        Handling handling,
        RejectionReason reason,
        Instant closedAt,
        MaintenanceRelay relay,
        long version) implements Incident {

    public Rejected {
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        report.requireRelayOfClosedIncident(relay);
        report.requireClosingAfter(handling, closedAt);
    }

    @Override
    public Rejected withRelay(MaintenanceRelay newRelay) {
        return new Rejected(report, handling, reason, closedAt, newRelay, version + 1);
    }
}
