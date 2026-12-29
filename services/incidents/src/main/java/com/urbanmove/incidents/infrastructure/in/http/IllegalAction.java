package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.Incident;

/** Acción que el estado de la incidencia o el de su relé no admite. */
record IllegalAction(Incident current, ActionRejection rejection) {

    Problem toProblem() {
        ActionName action = ActionName.of(rejection.action());
        String attempt = "Cannot perform action '" + action + "' on ";
        String incidentId = current.report().incidentId().value();
        return switch (rejection.cause()) {
            case INCIDENT_STATE -> {
                String state = IncidentStatus.of(current).name();
                yield Problem.invalidTransition(
                        attempt + nounFor(action) + incidentId + " in state " + state + ".", state, action.name());
            }
            case RELAY_STATE -> {
                String state = RelayStatus.of(current.relay()).name();
                yield Problem.invalidTransition(
                        attempt + "incident " + incidentId + " while maintenanceRelayStatus is " + state + ".",
                        state, action.name());
            }
        };
    }

    /** Para relanzar un relé, el único estado de la incidencia que lo impide es estar cerrada. */
    private static String nounFor(ActionName action) {
        return switch (action) {
            case START, RESOLVE, REJECT -> "incident ";
            case RETRY_RELAY -> "closed incident ";
        };
    }
}
