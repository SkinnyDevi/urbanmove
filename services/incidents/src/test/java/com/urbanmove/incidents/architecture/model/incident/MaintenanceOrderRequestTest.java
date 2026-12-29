package com.urbanmove.incidents.architecture.model.incident;

import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceReason;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Contenido de la petición de orden que se envía a `maintenance`. */
class MaintenanceOrderRequestTest {

    private static final String PREFIX = "inc-0089: ";

    @ParameterizedTest
    @CsvSource({"BREAKDOWN, BREAKDOWN", "LOCK_ISSUE, BREAKDOWN", "VANDALISM, VANDALISM"})
    void theReasonDependsOnTheIncidentType(IncidentType.WithOrder type, MaintenanceReason reason) {
        MaintenanceOrderRequest request = requestFor(type, "Broken.", T0.getEpochSecond());
        assertEquals(reason, request.reason());
        assertEquals(VEHICLE, request.vehicle());
        assertEquals(PREFIX + "Broken.", request.notes());
    }

    @Test
    void theKeyDependsOnlyOnTheIncidentId() {
        UUID key = UUID.nameUUIDFromBytes("urbanmove.incidents/maintenance-order/inc-0089".getBytes());
        assertEquals(key, requestFor(IncidentType.WithOrder.BREAKDOWN, "One.", 0).idempotencyKey());
        assertEquals(key, requestFor(IncidentType.WithOrder.VANDALISM, "Two.", 99).idempotencyKey());
    }

    @Test
    void notesAreCutAtTheLimitOfMaintenance() {
        int room = 1000 - PREFIX.length();
        assertEquals(PREFIX + "x".repeat(room), notesOf("x".repeat(room)));
        assertEquals(PREFIX + "x".repeat(room), notesOf("x".repeat(room + 1)));
    }

    @Test
    void notesNeverSplitASurrogatePair() {
        int room = 1000 - PREFIX.length();
        assertEquals(PREFIX + "x".repeat(room - 1), notesOf("x".repeat(room - 1) + "🚲"));
        assertEquals(PREFIX + "x".repeat(room - 2) + "🚲", notesOf("x".repeat(room - 2) + "🚲🚲"));
    }

    private static String notesOf(String description) {
        return requestFor(IncidentType.WithOrder.BREAKDOWN, description, 0).notes();
    }

    private static MaintenanceOrderRequest requestFor(
            IncidentType.WithOrder type, String description, long secondsLate) {
        Open open = new Open(report(type, description), new Queued(T0), 1);
        RelayClaim claim = open.claimRelay(T0.plusSeconds(secondsLate), POLICY);
        return assertInstanceOf(RelayClaim.Claimed.class, claim).request();
    }
}
