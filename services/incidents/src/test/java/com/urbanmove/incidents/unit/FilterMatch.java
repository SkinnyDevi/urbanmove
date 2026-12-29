package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Handling;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import java.util.Optional;

/** Aplica todos los filtros del listado, como hará la consulta real. */
record FilterMatch(IncidentFilter filter) {

    boolean accepts(Incident incident) {
        IncidentReport report = incident.report();
        return (filter.states().isEmpty() || filter.states().contains(stateOf(incident)))
                && matches(filter.type(), report.type())
                && matches(filter.vehicleId(), report.vehicle().vehicleId())
                && matches(filter.zoneId(), report.vehicle().zoneId())
                && matches(filter.userId(), report.userId())
                && (filter.technicianId().isEmpty() || filter.technicianId().equals(technicianOf(incident)));
    }

    private static <T> boolean matches(Optional<T> wanted, T actual) {
        return wanted.isEmpty() || wanted.get().equals(actual);
    }

    private static IncidentFilter.State stateOf(Incident incident) {
        return switch (incident) {
            case Open ignored -> IncidentFilter.State.OPEN;
            case InProgress ignored -> IncidentFilter.State.IN_PROGRESS;
            case Resolved ignored -> IncidentFilter.State.RESOLVED;
            case Rejected ignored -> IncidentFilter.State.REJECTED;
        };
    }

    private static Optional<UserId> technicianOf(Incident incident) {
        return switch (incident) {
            case Open ignored -> Optional.empty();
            case InProgress inProgress -> Optional.of(inProgress.assigned().technicianId());
            case Resolved resolved -> Optional.of(resolved.assigned().technicianId());
            case Rejected rejected -> technicianIn(rejected.handling());
        };
    }

    private static Optional<UserId> technicianIn(Handling handling) {
        return switch (handling) {
            case Unassigned ignored -> Optional.empty();
            case Assigned assigned -> Optional.of(assigned.technicianId());
        };
    }
}
