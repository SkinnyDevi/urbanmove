package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/** Atributos con los datos del reporte original. */
record ReportAttributes(Item item) {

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
                        Stream.of(IncidentType.WithOrder.values()), Stream.of(IncidentType.WithoutOrder.values()))
                .filter(type -> type.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown incident type " + name));
    }
}
