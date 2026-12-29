package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.Open;
import com.urbanmove.incidents.architecture.model.incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Resolved;

/** Estado de una incidencia tal como lo publica el contrato. */
enum IncidentStatus {
    OPEN,
    IN_PROGRESS,
    RESOLVED,
    REJECTED;

    static IncidentStatus of(Incident incident) {
        return switch (incident) {
            case Open ignored -> OPEN;
            case InProgress ignored -> IN_PROGRESS;
            case Resolved ignored -> RESOLVED;
            case Rejected ignored -> REJECTED;
        };
    }
}
