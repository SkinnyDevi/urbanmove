package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.relay.Failed;
import java.time.Instant;

/** Incidencia sin cerrar: admite el rechazo y relanzar un relé fallido. */
public sealed interface ActiveIncident extends Incident permits Open, InProgress {

    Handling handling();

    @Override
    default TransitionResult<Incident, ActionRejection> reject(RejectionReason reason, Instant now) {
        return new TransitionResult.Transitioned<>(new Rejected(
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
}
