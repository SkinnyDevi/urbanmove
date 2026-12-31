package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceReason;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Petición de orden a `maintenance`, idéntica en todos los envíos de una misma incidencia. */
public record MaintenanceOrderRequest(
        UUID idempotencyKey, ReportedVehicle vehicle, MaintenanceReason reason, String notes) {

    private static final String KEY_PURPOSE = "urbanmove.incidents/maintenance-order/";
    private static final int MAX_NOTES_LENGTH = 1000;

    public static MaintenanceOrderRequest of(IncidentReport report, MaintenanceReason reason) {
        return new MaintenanceOrderRequest(
                keyFor(report.incidentId()), report.vehicle(), reason, notesFor(report));
    }

    private static UUID keyFor(IncidentId incidentId) {
        return UUID.nameUUIDFromBytes((KEY_PURPOSE + incidentId.value()).getBytes(StandardCharsets.UTF_8));
    }

    /** `maintenance` mide `notes` en unidades UTF-16: se recorta ahí sin partir un par sustituto. */
    private static String notesFor(IncidentReport report) {
        String notes = report.incidentId().value() + ": " + report.description().value();
        if (notes.length() <= MAX_NOTES_LENGTH) {
            return notes;
        }
        boolean splitsPair = Character.isSurrogatePair(
                notes.charAt(MAX_NOTES_LENGTH - 1), notes.charAt(MAX_NOTES_LENGTH));
        return notes.substring(0, splitsPair ? MAX_NOTES_LENGTH - 1 : MAX_NOTES_LENGTH);
    }
}
