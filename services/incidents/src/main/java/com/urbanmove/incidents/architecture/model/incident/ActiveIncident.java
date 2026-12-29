package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import java.time.Instant;

/** Incidencia sin cerrar: admite el rechazo y relanzar un relé fallido. */
public sealed interface ActiveIncident extends Incident permits ActiveIncident.Open, ActiveIncident.InProgress {

    Handling handling();

    @Override
    default TransitionResult<Incident, ActionRejection> reject(RejectionReason reason, Instant now) {
        return new TransitionResult.Transitioned<>(new Incident.Rejected(
                report(),
                handling(),
                reason,
                report().nextChange(handling(), now),
                relay().afterClosing(),
                version() + 1));
    }

    @Override
    default TransitionResult<Incident, ActionRejection> retryRelay(Instant now) {
        if (relay() instanceof Failed failed) {
            return new TransitionResult.Transitioned<>(withRelay(failed.relaunch(now)));
        }
        return ActionRejection.byRelay(new IncidentAction.RetryRelay());
    }

    /** Incidencia reportada que nadie atiende todavía. */
    record Open(IncidentReport report, MaintenanceRelay relay, long version) implements ActiveIncident {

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

    /** Incidencia que atiende un técnico. */
    record InProgress(IncidentReport report, Assigned assigned, MaintenanceRelay relay, long version)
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
            return new TransitionResult.Transitioned<>(new Incident.Resolved(
                    report,
                    assigned,
                    resolution,
                    report.nextChange(assigned, now),
                    relay.afterClosing(),
                    version + 1));
        }
    }
}
