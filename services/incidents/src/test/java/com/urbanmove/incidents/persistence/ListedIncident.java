package com.urbanmove.incidents.persistence;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.USER;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.time.Instant;
import java.util.Optional;

/** Datos de una incidencia que importan en los listados. */
public record ListedIncident(
        String id, Instant reportedAt, UserId userId, IncidentType type, String vehicleId, String zoneId) {

    public static ListedIncident at(String id, Instant reportedAt) {
        return new ListedIncident(
                id, reportedAt, USER.userId(), IncidentType.WithOrder.BREAKDOWN, "veh-1", "tafira");
    }

    public ListedIncident by(UserId newUserId) {
        return new ListedIncident(id, reportedAt, newUserId, type, vehicleId, zoneId);
    }

    public ListedIncident of(IncidentType newType) {
        return new ListedIncident(id, reportedAt, userId, newType, vehicleId, zoneId);
    }

    public ListedIncident on(String newVehicleId) {
        return new ListedIncident(id, reportedAt, userId, type, newVehicleId, zoneId);
    }

    public ListedIncident in(String newZoneId) {
        return new ListedIncident(id, reportedAt, userId, type, vehicleId, newZoneId);
    }

    public Incident open() {
        return Open.from(report());
    }

    /** La incidencia en el estado indicado, atendida por el técnico de ejemplo salvo si se rechaza sin atender. */
    public Incident as(State state) {
        Assigned assigned = new Assigned(TECHNICIAN.userId(), reportedAt);
        Linked relay = new Linked(ORDER_ID, 1);
        return switch (state) {
            case OPEN -> open();
            case IN_PROGRESS -> new InProgress(report(), assigned, relay, 2);
            case RESOLVED -> new Resolved(report(), assigned, RESOLUTION, reportedAt, relay, 3);
            case REJECTED -> new Rejected(report(), new Unassigned(), REASON, reportedAt, relay, 2);
        };
    }

    private IncidentReport report() {
        return new IncidentReport(
                new IncidentId(id),
                new ReportedVehicle(new VehicleId(vehicleId), VehicleType.BIKE, new ZoneId(zoneId)),
                userId,
                type,
                new IncidentDescription("Broken."),
                Optional.empty(),
                reportedAt,
                CORRELATION_ID);
    }
}
