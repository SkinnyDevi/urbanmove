package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending;

/** Estado de un relé tal como lo publica el contrato. */
enum RelayStatus {
    NOT_APPLICABLE,
    PENDING,
    LINKED,
    FAILED;

    static RelayStatus of(MaintenanceRelay relay) {
        return switch (relay) {
            case NotApplicable ignored -> NOT_APPLICABLE;
            case Pending ignored -> PENDING;
            case Linked ignored -> LINKED;
            case Failed ignored -> FAILED;
        };
    }
}
