package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.IncidentAction;

/** Acción sobre una incidencia tal como la publica el contrato. */
enum ActionName {
    START,
    RESOLVE,
    REJECT,
    RETRY_RELAY;

    static ActionName of(IncidentAction action) {
        return switch (action) {
            case IncidentAction.Start ignored -> START;
            case IncidentAction.Resolve ignored -> RESOLVE;
            case IncidentAction.Reject ignored -> REJECT;
            case IncidentAction.RetryRelay ignored -> RETRY_RELAY;
        };
    }
}
