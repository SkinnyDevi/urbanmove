package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;

/** Casos de uso que ofrece la API. */
public record UseCases(
        ReportIncident report, GetIncident get, ListIncidents list, PerformIncidentAction perform) {
}
