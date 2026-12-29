package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Handling;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Esquema `Incident` del contrato: los campos sin valor van a null y solo `location` se omite. */
record IncidentBody(Incident incident) {

    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    ObjectNode toJson() {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        putReport(body, incident.report());
        putRelay(body, incident.relay());
        putProgress(body);
        return body;
    }

    private void putReport(ObjectNode body, IncidentReport report) {
        body.put("incidentId", report.incidentId().value())
                .put("vehicleId", report.vehicle().vehicleId().value())
                .put("vehicleType", report.vehicle().type().name())
                .put("zoneId", report.vehicle().zoneId().value())
                .put("userId", report.userId().value())
                .put("type", report.type().name())
                .put("description", report.description().value())
                .put("status", IncidentStatus.of(incident).name())
                .put("reportedAt", textOf(report.reportedAt()));
        report.location().ifPresent(location ->
                body.putObject("location").put("lat", location.lat()).put("lon", location.lon()));
    }

    private static void putRelay(ObjectNode body, MaintenanceRelay relay) {
        body.putNull("maintenanceOrderId")
                .put("maintenanceRelayStatus", RelayStatus.of(relay).name())
                .put("maintenanceRelayAttempts", relay.attempts())
                .put("maintenanceRelayLastError", relay.recordedError().map(RelayError::text).orElse(null));
        if (relay instanceof Linked linked) {
            body.put("maintenanceOrderId", linked.orderId().value());
        }
    }

    private void putProgress(ObjectNode body) {
        body.putNull("technicianId").putNull("startedAt").putNull("resolution").putNull("rejectionReason")
                .putNull("closedAt");
        switch (incident) {
            case Open ignored -> { }
            case InProgress inProgress -> putHandling(body, inProgress.assigned());
            case Resolved resolved -> {
                putHandling(body, resolved.assigned());
                body.put("resolution", resolved.resolution().value()).put("closedAt", textOf(resolved.closedAt()));
            }
            case Rejected rejected -> {
                putHandling(body, rejected.handling());
                body.put("rejectionReason", rejected.reason().value()).put("closedAt", textOf(rejected.closedAt()));
            }
        }
    }

    private static void putHandling(ObjectNode body, Handling handling) {
        switch (handling) {
            case Unassigned ignored -> { }
            case Assigned(var technicianId, var startedAt) ->
                    body.put("technicianId", technicianId.value()).put("startedAt", textOf(startedAt));
        }
    }

    private static String textOf(Instant instant) {
        return UTC_MILLIS.format(instant);
    }
}
