package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import java.time.Instant;

/** Incidencia reportada que nadie atiende todavía. */
public record Open(IncidentReport report, MaintenanceRelay relay, long version) implements ActiveIncident {

    public Open {
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        report.requireRelayOfActiveIncident(relay);
    }

    public static Open from(IncidentReport report) {
        return new Open(report, report.type().initialRelay(report.reportedAt()), 1);
    }

    @Override
    public Handling handling() {
        return new Unassigned();
    }

    @Override
    public Open withRelay(MaintenanceRelay newRelay) {
        return new Open(report, newRelay, version + 1);
    }

    @Override
    public TransitionResult<Incident, ActionRejection> start(UserId technicianId, Instant now) {
        Assigned assigned = new Assigned(technicianId, report.nextChange(handling(), now));
        return new TransitionResult.Transitioned<>(new InProgress(report, assigned, relay, version + 1));
    }
}
