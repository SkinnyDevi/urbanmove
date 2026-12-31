package com.urbanmove.incidents.architecture.model.incident.action;

import com.urbanmove.incidents.architecture.model.access.Permission;

/** Relanzar un relé fallido. */
public record RetryRelayAction() implements IncidentAction {

    @Override
    public Permission requiredPermission() {
        return Permission.RETRY_RELAY;
    }
}
