package com.urbanmove.incidents.architecture.model.incident.action;

import com.urbanmove.incidents.architecture.model.access.Permission;

/** Acción que se puede pedir sobre una incidencia. */
public sealed interface IncidentAction
        permits StartAction, ResolveAction, RejectAction, RetryRelayAction {

    default Permission requiredPermission() {
        return Permission.HANDLE;
    }
}
