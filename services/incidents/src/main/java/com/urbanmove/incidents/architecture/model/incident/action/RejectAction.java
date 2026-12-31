package com.urbanmove.incidents.architecture.model.incident.action;

import com.urbanmove.incidents.architecture.model.incident.RejectionReason;

/** Cerrarla como rechazada. */
public record RejectAction(RejectionReason reason) implements IncidentAction {}
