package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;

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
