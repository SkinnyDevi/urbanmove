package com.urbanmove.incidents.architecture.model.incident.action;

import com.urbanmove.incidents.architecture.model.incident.Resolution;

/** Cerrarla como resuelta. */
public record ResolveAction(Resolution resolution) implements IncidentAction {}
