package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Handling;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;

/** Elemento `INCIDENT#`: la incidencia completa, con su relé y sus posiciones en los índices. */
record IncidentItem(Item item) {

    static IncidentItem of(Incident incident) {
        IncidentReport report = incident.report();
        State state = stateOf(incident);
        String position = SortKey.of(report).text();
        return new IncidentItem(Item.of(ItemKey.ofIncident(report.incidentId()))
                .in(IndexPartition.ofState(state), position)
                .in(IndexPartition.ofReporter(report.userId()), position)
                .with(Attribute.STATUS, state.name())
                .with(Attribute.VERSION, incident.version())
                .and(ReportAttributes.of(report).item())
                .and(RelayAttributes.of(incident.relay()).item())
                .and(progressOf(incident)));
    }

    Incident toIncident() {
        return item.read(stored -> rebuild());
    }

    private static State stateOf(Incident incident) {
        return switch (incident) {
            case Open ignored -> State.OPEN;
            case InProgress ignored -> State.IN_PROGRESS;
            case Resolved ignored -> State.RESOLVED;
            case Rejected ignored -> State.REJECTED;
        };
    }

    private static Item progressOf(Incident incident) {
        return switch (incident) {
            case Open ignored -> Item.EMPTY;
            case InProgress inProgress -> attributesOf(inProgress.assigned());
            case Resolved resolved -> attributesOf(resolved.assigned())
                    .with(Attribute.RESOLUTION, resolved.resolution().value())
                    .with(Attribute.CLOSED_AT, resolved.closedAt());
            case Rejected rejected -> attributesOf(rejected.handling())
                    .with(Attribute.REJECTION_REASON, rejected.reason().value())
                    .with(Attribute.CLOSED_AT, rejected.closedAt());
        };
    }

    private static Item attributesOf(Handling handling) {
        return switch (handling) {
            case Unassigned ignored -> Item.EMPTY;
            case Assigned(var technicianId, var startedAt) -> Item.EMPTY
                    .with(Attribute.TECHNICIAN_ID, technicianId.value())
                    .with(Attribute.STARTED_AT, startedAt);
        };
    }

    private Incident rebuild() {
        IncidentReport report = new ReportAttributes(item).toReport();
        MaintenanceRelay relay = new RelayAttributes(item).toRelay();
        long version = item.longNumber(Attribute.VERSION);
        return switch (State.valueOf(item.text(Attribute.STATUS))) {
            case OPEN -> new Open(report, relay, version);
            case IN_PROGRESS -> new InProgress(report, assigned(), relay, version);
            case RESOLVED -> new Resolved(
                    report, assigned(), new Resolution(item.text(Attribute.RESOLUTION)),
                    item.instant(Attribute.CLOSED_AT), relay, version);
            case REJECTED -> new Rejected(
                    report, handling(), new RejectionReason(item.text(Attribute.REJECTION_REASON)),
                    item.instant(Attribute.CLOSED_AT), relay, version);
        };
    }

    private Handling handling() {
        return item.hasAny(Attribute.TECHNICIAN_ID, Attribute.STARTED_AT) ? assigned() : new Unassigned();
    }

    private Assigned assigned() {
        return new Assigned(
                new UserId(item.text(Attribute.TECHNICIAN_ID)), item.instant(Attribute.STARTED_AT));
    }
}
