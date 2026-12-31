package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import java.time.Instant;

/** Incidencia cerrada como resuelta (terminal). */
public record Resolved(
        IncidentReport report,
        Assigned assigned,
        Resolution resolution,
        Instant closedAt,
        MaintenanceRelay relay,
        long version) implements Incident {

    public Resolved {
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        report.requireRelayOfClosedIncident(relay);
        report.requireClosingAfter(assigned, closedAt);
    }

    @Override
    public Resolved withRelay(MaintenanceRelay newRelay) {
        return new Resolved(report, assigned, resolution, closedAt, newRelay, version + 1);
    }
}
