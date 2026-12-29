package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.relay.RetryPolicy;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Datos de ejemplo compartidos por los tests. */
public interface IncidentSamples {

    Instant T0 = Instant.parse("2026-11-15T10:30:00Z");
    UUID CORRELATION_ID = UUID.fromString("7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01");
    IncidentId INCIDENT_ID = new IncidentId("inc-0089");
    MaintenanceOrderId ORDER_ID = new MaintenanceOrderId("mnt-0012");
    ReportedVehicle VEHICLE =
            new ReportedVehicle(new VehicleId("veh-0042"), VehicleType.SCOOTER, new ZoneId("tafira"));

    Caller.Human USER = human("usr-0007", Role.USER);
    Caller.Human OTHER_USER = human("usr-0008", Role.USER);
    Caller.Human TECHNICIAN = human("usr-0102", Role.MAINTENANCE);
    Caller.Human ADMIN = human("usr-0001", Role.ADMIN);

    Resolution RESOLUTION = new Resolution("Replaced the rear brake cable.");
    RejectionReason REASON = new RejectionReason("Duplicate report.");
    RelayError ERROR = new RelayError("maintenance is unreachable");
    RetryPolicy POLICY = RetryPolicy.standard(longest -> longest);

    static Caller.Human human(String userId, Role role) {
        return new Caller.Human(new UserId(userId), RoleSet.of(role));
    }

    static IncidentReport report(IncidentType type) {
        return report(type, "Rear brake cable is loose.");
    }

    static IncidentReport report(IncidentType type, String description) {
        return report(INCIDENT_ID, type, description);
    }

    static IncidentReport report(IncidentId incidentId, IncidentType type, String description) {
        return new IncidentReport(
                incidentId,
                VEHICLE,
                USER.userId(),
                type,
                new IncidentDescription(description),
                Optional.of(new Location(28.0725, -15.4514)),
                T0,
                CORRELATION_ID);
    }

    /** Avería abierta con el relé indicado. */
    static Open open(MaintenanceRelay relay) {
        return new Open(report(IncidentType.WithOrder.BREAKDOWN), relay, 1);
    }

    static Open open(IncidentId incidentId, MaintenanceRelay relay) {
        return new Open(report(incidentId, IncidentType.WithOrder.BREAKDOWN, "Broken."), relay, 1);
    }

    static Assigned assigned() {
        return new Assigned(TECHNICIAN.userId(), T0.plusSeconds(60));
    }

    static InProgress inProgress(MaintenanceRelay relay) {
        return new InProgress(report(IncidentType.WithOrder.BREAKDOWN), assigned(), relay, 2);
    }

    static Resolved resolved(MaintenanceRelay relay) {
        IncidentReport report = report(IncidentType.WithOrder.BREAKDOWN);
        return new Resolved(report, assigned(), RESOLUTION, T0.plusSeconds(120), relay, 3);
    }

    static Rejected rejected(MaintenanceRelay relay) {
        IncidentReport report = report(IncidentType.WithOrder.BREAKDOWN);
        return new Rejected(report, new Unassigned(), REASON, T0.plusSeconds(120), relay, 2);
    }
}
