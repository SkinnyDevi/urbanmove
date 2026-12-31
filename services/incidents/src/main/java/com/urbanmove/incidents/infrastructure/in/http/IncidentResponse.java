package com.urbanmove.incidents.infrastructure.in.http;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.InProgress;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Resolved;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Esquema `Incident` del contrato: los campos sin valor van a null y solo `location` se omite. */
record IncidentResponse(Incident incident) {

    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    /** Esquema `IncidentPage` del contrato; `nextCursor` es null en la última página. */
    static ObjectNode pageToJson(IncidentPage page) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        ArrayNode items = body.putArray("items");
        for (Incident incident : page.items()) {
            items.add(new IncidentResponse(incident).toJson());
        }
        return body.put("nextCursor", page.nextCursor().orElse(null));
    }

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

    /** Estado de un relé tal como lo publica el contrato. */
    enum RelayStatus {
        NOT_APPLICABLE,
        PENDING,
        LINKED,
        FAILED;

        static RelayStatus of(MaintenanceRelay relay) {
            return switch (relay) {
                case NotApplicable ignored -> NOT_APPLICABLE;
                case Pending ignored -> PENDING;
                case Linked ignored -> LINKED;
                case Failed ignored -> FAILED;
            };
        }
    }
}
