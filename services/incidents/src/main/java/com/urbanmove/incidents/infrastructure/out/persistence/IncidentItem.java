package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.InProgress;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Resolved;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexPartition;
import com.urbanmove.incidents.infrastructure.out.persistence.RelayItem.RelayAttributes;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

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

    /** Atributos con los datos del reporte original. */
    private record ReportAttributes(Item item) {

        static ReportAttributes of(IncidentReport report) {
            return new ReportAttributes(Item.EMPTY
                    .with(Attribute.INCIDENT_ID, report.incidentId().value())
                    .with(Attribute.VEHICLE_ID, report.vehicle().vehicleId().value())
                    .with(Attribute.VEHICLE_TYPE, report.vehicle().type().name())
                    .with(Attribute.ZONE_ID, report.vehicle().zoneId().value())
                    .with(Attribute.USER_ID, report.userId().value())
                    .with(Attribute.TYPE, report.type().name())
                    .with(Attribute.DESCRIPTION, report.description().value())
                    .with(Attribute.REPORTED_AT, report.reportedAt())
                    .with(Attribute.CORRELATION_ID, report.correlationId().toString())
                    .and(report.location().map(ReportAttributes::coordinates).orElse(Item.EMPTY)));
        }

        IncidentReport toReport() {
            return new IncidentReport(
                    new IncidentId(item.text(Attribute.INCIDENT_ID)),
                    vehicle(),
                    new UserId(item.text(Attribute.USER_ID)),
                    typeNamed(item.text(Attribute.TYPE)),
                    new IncidentDescription(item.text(Attribute.DESCRIPTION)),
                    location(),
                    item.instant(Attribute.REPORTED_AT),
                    UUID.fromString(item.text(Attribute.CORRELATION_ID)));
        }

        private ReportedVehicle vehicle() {
            return new ReportedVehicle(
                    new VehicleId(item.text(Attribute.VEHICLE_ID)),
                    VehicleType.valueOf(item.text(Attribute.VEHICLE_TYPE)),
                    new ZoneId(item.text(Attribute.ZONE_ID)));
        }

        /** Se guardan como texto porque el número de DynamoDB no admite todos los valores de `double`. */
        private static Item coordinates(Location location) {
            return Item.EMPTY
                    .with(Attribute.LAT, Double.toString(location.lat()))
                    .with(Attribute.LON, Double.toString(location.lon()));
        }

        private Optional<Location> location() {
            if (!item.hasAny(Attribute.LAT, Attribute.LON)) {
                return Optional.empty();
            }
            return Optional.of(new Location(
                    Double.parseDouble(item.text(Attribute.LAT)), Double.parseDouble(item.text(Attribute.LON))));
        }

        private static IncidentType typeNamed(String name) {
            return Stream.<IncidentType>concat(
                            Stream.of(WithOrder.values()), Stream.of(WithoutOrder.values()))
                    .filter(type -> type.name().equals(name))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown incident type " + name));
        }
    }
}
