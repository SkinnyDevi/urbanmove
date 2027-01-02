package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import java.time.Instant;

/** Incidencia que atiende un técnico. */
public record InProgress(IncidentReport report, Assigned assigned, MaintenanceRelay relay, long version)
        implements ActiveIncident {

    public InProgress {
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        report.requireRelayOfActiveIncident(relay);
        report.requireStartAfterReport(assigned);
    }

    @Override
    public Handling handling() {
        return assigned;
    }

    @Override
    public InProgress withRelay(MaintenanceRelay newRelay) {
        return new InProgress(report, assigned, newRelay, version + 1);
    }

    @Override
    public TransitionResult<Incident, ActionRejection> resolve(Resolution resolution, Instant now) {
        return new TransitionResult.Transitioned<>(new Resolved(
                report,
                assigned,
                resolution,
                report.nextChange(assigned, now),
                relay.afterClosing(),
                version + 1));
    }
}
