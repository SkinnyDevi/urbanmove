package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;

/** Acción ilegal y qué estado la impide. */
public record ActionRejection(IncidentAction action, Cause cause) {

    static TransitionResult<Incident, ActionRejection> byIncident(IncidentAction action) {
        return new TransitionResult.Rejected<>(new ActionRejection(action, Cause.INCIDENT_STATE));
    }

    static TransitionResult<Incident, ActionRejection> byRelay(IncidentAction action) {
        return new TransitionResult.Rejected<>(new ActionRejection(action, Cause.RELAY_STATE));
    }

    /** Estado que impide la acción. */
    public enum Cause {
        INCIDENT_STATE,
        RELAY_STATE
    }
}
