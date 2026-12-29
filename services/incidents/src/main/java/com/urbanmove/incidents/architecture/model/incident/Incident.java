package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.relay.ClaimResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending;
import com.urbanmove.incidents.architecture.model.relay.RetryPolicy;
import java.time.Instant;

/** Incidencia como máquina de estados: cada estado redefine solo las acciones que admite. */
public sealed interface Incident permits ActiveIncident, Resolved, Rejected {

    IncidentReport report();

    MaintenanceRelay relay();

    long version();

    /** Misma incidencia con otro relé y la versión siguiente. */
    Incident withRelay(MaintenanceRelay relay);

    /** Aplica la acción; `userId` es quien la pide y queda como técnico al empezar a atenderla. */
    default TransitionResult<Incident, ActionRejection> perform(IncidentAction action, UserId userId, Instant now) {
        return switch (action) {
            case IncidentAction.Start ignored -> start(userId, now);
            case IncidentAction.Resolve(var resolution) -> resolve(resolution, now);
            case IncidentAction.Reject(var reason) -> reject(reason, now);
            case IncidentAction.RetryRelay ignored -> retryRelay(now);
        };
    }

    default TransitionResult<Incident, ActionRejection> start(UserId technicianId, Instant now) {
        return ActionRejection.byIncident(new IncidentAction.Start());
    }

    default TransitionResult<Incident, ActionRejection> resolve(Resolution resolution, Instant now) {
        return ActionRejection.byIncident(new IncidentAction.Resolve(resolution));
    }

    default TransitionResult<Incident, ActionRejection> reject(RejectionReason reason, Instant now) {
        return ActionRejection.byIncident(new IncidentAction.Reject(reason));
    }

    default TransitionResult<Incident, ActionRejection> retryRelay(Instant now) {
        return ActionRejection.byIncident(new IncidentAction.RetryRelay());
    }

    /** Reclama el relé en cualquier estado de la incidencia, también cerrada. */
    default RelayClaim claimRelay(Instant now, RetryPolicy policy) {
        if (!(relay() instanceof Pending pending) || !(report().type() instanceof IncidentType.WithOrder type)) {
            return new RelayClaim.NotClaimable();
        }
        return switch (pending.claim(now, policy)) {
            case ClaimResult.NotDue ignored -> new RelayClaim.NotClaimable();
            case ClaimResult.Exhausted(var failed) -> new RelayClaim.Exhausted(withRelay(failed), failed);
            case ClaimResult.Claimed(var sending) -> new RelayClaim.Claimed(
                    withRelay(sending), sending, MaintenanceOrderRequest.of(report(), type.reason()));
        };
    }
}
