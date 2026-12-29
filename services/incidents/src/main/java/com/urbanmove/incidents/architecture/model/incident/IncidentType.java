package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceReason;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import java.time.Instant;

/** Tipo de incidencia, separado según necesite o no una orden de `maintenance`. */
public sealed interface IncidentType {

    String name();

    MaintenanceRelay initialRelay(Instant reportedAt);

    /** Tipos que abren una orden de mantenimiento. */
    enum WithOrder implements IncidentType {
        BREAKDOWN(MaintenanceReason.BREAKDOWN),
        LOCK_ISSUE(MaintenanceReason.BREAKDOWN),
        VANDALISM(MaintenanceReason.VANDALISM);

        private final MaintenanceReason reason;

        WithOrder(MaintenanceReason reason) {
            this.reason = reason;
        }

        public MaintenanceReason reason() {
            return reason;
        }

        @Override
        public MaintenanceRelay initialRelay(Instant reportedAt) {
            return new Queued(reportedAt);
        }
    }

    /** Tipos sin nada que reparar. */
    enum WithoutOrder implements IncidentType {
        MISSING_VEHICLE;

        @Override
        public MaintenanceRelay initialRelay(Instant reportedAt) {
            return new NotApplicable();
        }
    }
}
