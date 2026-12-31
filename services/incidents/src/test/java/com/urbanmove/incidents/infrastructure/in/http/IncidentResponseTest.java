package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.json;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.assigned;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.IncidentSamples.rejected;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static com.urbanmove.incidents.unit.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.unit.IncidentSamples;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Cuerpo publicado de cada estado de la incidencia y de su relé. */
class IncidentResponseTest {

    private static final String REPORTED = """
            {"incidentId": "inc-0089", "vehicleId": "veh-0042", "vehicleType": "SCOOTER", "zoneId": "tafira",
             "userId": "usr-0007", "type": "BREAKDOWN", "description": "Rear brake cable is loose.",
             "status": "OPEN", "reportedAt": "2026-11-15T10:30:00.000Z", "location": {"lat": 28.0725, "lon": -15.4514},
             "maintenanceOrderId": null, "maintenanceRelayStatus": "FAILED", "maintenanceRelayAttempts": 5,
             "maintenanceRelayLastError": "maintenance is unreachable", "technicianId": null, "startedAt": null,
             "resolution": null, "rejectionReason": null, "closedAt": null}
            """;

    @ParameterizedTest
    @MethodSource("states")
    void eachStatePublishesOnlyItsOwnData(Incident incident, String changes) {
        assertEquals(expected(changes), new IncidentResponse(incident).toJson());
    }

    private static Stream<Arguments> states() {
        Failed relay = new Failed(5, ERROR);
        String started = "\"technicianId\": \"usr-0102\", \"startedAt\": \"2026-11-15T10:31:00.000Z\"";
        String closed = "\"closedAt\": \"2026-11-15T10:32:00.000Z\"";
        String rejection = "\"status\": \"REJECTED\", \"rejectionReason\": \"Duplicate report.\", " + closed;
        IncidentReport report = report(WithOrder.BREAKDOWN);
        return Stream.of(
                arguments(open(relay), "{}"),
                arguments(inProgress(relay), "{\"status\": \"IN_PROGRESS\", " + started + "}"),
                arguments(resolved(relay), "{\"status\": \"RESOLVED\", \"resolution\": "
                        + "\"Replaced the rear brake cable.\", " + started + ", " + closed + "}"),
                arguments(rejected(relay), "{" + rejection + "}"),
                arguments(
                        new Rejected(report, assigned(), REASON, T0.plusSeconds(120), relay, 3),
                        "{" + rejection + ", " + started + "}"));
    }

    @ParameterizedTest
    @MethodSource("relays")
    void eachRelayPublishesItsStatusAttemptsAndError(Incident incident, String changes) {
        assertEquals(expected(changes), new IncidentResponse(incident).toJson());
    }

    private static Stream<Arguments> relays() {
        String attempts = "\"maintenanceRelayAttempts\": ";
        String noError = ", \"maintenanceRelayLastError\": null";
        String pending = "{\"maintenanceRelayStatus\": \"PENDING\", " + attempts;
        return Stream.of(
                arguments(open(new Queued(T0)), pending + "0" + noError + "}"),
                arguments(open(new Relaunched(T0)), pending + "0" + noError + "}"),
                arguments(open(new Sending(1, T0, Optional.empty())), pending + "1" + noError + "}"),
                arguments(open(new Sending(2, T0, Optional.of(ERROR))), pending + "2}"),
                arguments(open(new Waiting(3, ERROR, T0)), pending + "3}"),
                arguments(open(new Failed(5, ERROR)), "{}"),
                arguments(
                        resolved(new NotApplicable()),
                        "{\"maintenanceRelayStatus\": \"NOT_APPLICABLE\", " + attempts + "0" + noError
                                + ", \"status\": \"RESOLVED\", \"resolution\": \"Replaced the rear brake cable.\", "
                                + "\"technicianId\": \"usr-0102\", \"startedAt\": \"2026-11-15T10:31:00.000Z\", "
                                + "\"closedAt\": \"2026-11-15T10:32:00.000Z\"}"),
                arguments(
                        open(new Linked(ORDER_ID, 1)),
                        "{\"maintenanceRelayStatus\": \"LINKED\", " + attempts + "1" + noError
                                + ", \"maintenanceOrderId\": \"mnt-0012\"}"));
    }

    @Test
    void anAbsentLocationIsOmittedAndTheTimesAreInMilliseconds() {
        IncidentReport sample = report(WithoutOrder.MISSING_VEHICLE);
        Incident incident = new Open(
                new IncidentReport(
                        INCIDENT_ID, sample.vehicle(), sample.userId(), sample.type(), sample.description(),
                        Optional.empty(), T0.plusNanos(123_999_999), IncidentSamples.CORRELATION_ID),
                new NotApplicable(), 1);
        ObjectNode body = new IncidentResponse(incident).toJson();
        assertFalse(body.has("location"));
        assertEquals("MISSING_VEHICLE", body.path("type").asText());
        assertEquals("2026-11-15T10:30:00.123Z", body.path("reportedAt").asText());
    }

    @Test
    void aPageHasItsItemsInOrderAndTheNextCursorOrNull() {
        List<Incident> incidents = List.of(open(new Queued(T0)), inProgress(new Queued(T0)));
        ObjectNode page = IncidentResponse.pageToJson(new IncidentPage(incidents, Optional.of("next")));
        assertEquals(2, page.path("items").size());
        assertEquals("OPEN", page.path("items").path(0).path("status").asText());
        assertEquals("next", page.path("nextCursor").asText());
        ObjectNode last = IncidentResponse.pageToJson(new IncidentPage(List.of(), Optional.empty()));
        assertEquals("{\"items\":[],\"nextCursor\":null}", last.toString());
    }

    private static JsonNode expected(String changes) {
        return ((ObjectNode) json(REPORTED)).setAll((ObjectNode) json(changes));
    }
}
