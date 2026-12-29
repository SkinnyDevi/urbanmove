package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.access.Permission;

/** Acción que se puede pedir sobre una incidencia. */
public sealed interface IncidentAction {

    default Permission requiredPermission() {
        return Permission.HANDLE;
    }

    /** Empezar a atenderla. */
    record Start() implements IncidentAction {
    }

    /** Cerrarla como resuelta. */
    record Resolve(Resolution resolution) implements IncidentAction {
    }

    /** Cerrarla como rechazada. */
    record Reject(RejectionReason reason) implements IncidentAction {
    }

    /** Relanzar un relé fallido. */
    record RetryRelay() implements IncidentAction {

        @Override
        public Permission requiredPermission() {
            return Permission.RETRY_RELAY;
        }
    }
}
