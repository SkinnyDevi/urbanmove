package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.USER;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.RawHttp;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lo que recibe cada caso de uso, leído de la petición. */
class CommandsTest extends ApiScenario {

    private static final UUID KEY = UUID.fromString("0a1b2c3d-4b5e-4c8d-9a1f-2e6b7c8d9e01");

    @Test
    void aReportCarriesTheUserTheBodyAndTheHeaders() {
        useCases.answerWith(new ReportIncident.Outcome.Reported(open(new Queued(T0))));
        String body = VALID_REPORT.replace("}", ", \"location\": {\"lat\": 28.0725, \"lon\": -15.4514}}");
        HttpResponse<String> response = send(Call.post("/incidents", body)
                .as(USER_TOKEN)
                .with("Idempotency-Key", KEY.toString().toUpperCase())
                .with("X-Correlation-Id", CORRELATION_ID.toString()));
        assertEquals(201, response.statusCode());
        assertEquals(List.of("/incidents/inc-0089"), response.headers().allValues("Location"));
        ReportIncident.Command expected = new ReportIncident.Command(
                USER, new VehicleId("veh-0042"), IncidentType.WithOrder.BREAKDOWN,
                new IncidentDescription("Broken brake."), Optional.of(new Location(28.0725, -15.4514)),
                KEY, CORRELATION_ID);
        assertEquals(List.of(expected), useCases.received());
    }

    private static Stream<Arguments> actions() {
        return Stream.of(
                arguments(Operations.START, new IncidentAction.Start()),
                arguments(Operations.RESOLVE, new IncidentAction.Resolve(new Resolution("Fixed."))),
                arguments(Operations.REJECT, new IncidentAction.Reject(new RejectionReason("Duplicate."))));
    }

    @ParameterizedTest
    @MethodSource("actions")
    void anActionCarriesTheTechnicianTheIncidentAndTheKey(Call operation, IncidentAction action) {
        useCases.answerWith(new PerformIncidentAction.Outcome.Applied(open(new Queued(T0))));
        assertEquals(200, send(operation.as(TECHNICIAN_TOKEN).with("Idempotency-Key", KEY.toString())).statusCode());
        assertEquals(
                List.of(new PerformIncidentAction.Command(TECHNICIAN, INCIDENT_ID, action, KEY)),
                useCases.received());
    }

    @Test
    void anAdministratorRelaunchesARelayAndAUserReadsAnIncident() {
        useCases.answerWith(new PerformIncidentAction.Outcome.Applied(open(new Queued(T0))));
        send(Operations.RETRY_RELAY.as(ADMIN_TOKEN));
        var command = (PerformIncidentAction.Command) useCases.received().getFirst();
        assertEquals(new IncidentAction.RetryRelay(), command.action());
        useCases.answerWith(new GetIncident.Outcome.Forbidden());
        assertProblem(403, "/problems/forbidden", send(Operations.GET.as(USER_TOKEN)));
        assertEquals(new GetIncident.Query(USER, INCIDENT_ID), useCases.received().getLast());
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "0a1b2c3d", "1-2-3-4-5", "0a1b2c3d-4b5e-4c8d-9a1f-2e6b7c8d9e01,"})
    void theIdempotencyKeyMustBeAUuid(String key) {
        assertEquals("Idempotency-Key must be a UUID", errorOf(send(
                Operations.START.as(ADMIN_TOKEN).with("Idempotency-Key", key)).body()));
    }

    @ParameterizedTest
    @CsvSource({"'', is required", "'Idempotency-Key: a\r\nIdempotency-Key: b\r\n', must appear only once"})
    void theIdempotencyKeyMustAppearExactlyOnce(String keys, String message) throws Exception {
        RawHttp reply = RawHttp.exchange(server.port(), "POST /incidents/inc-1/start HTTP/1.1\r\nHost: x\r\n"
                + "Connection: close\r\nAuthorization: Bearer " + ADMIN_TOKEN + "\r\n" + keys + "\r\n");
        assertEquals("Idempotency-Key " + message, errorOf(reply.body()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            resolve | {}                             | resolution is required
            resolve | {"resolution": null}           | resolution must be a string
            resolve | {"resolution": ""}             | resolution length must be between 1 and 1000
            resolve | {"resolution": "a", "x": 1}    | body only accepts resolution
            resolve | {"resolution": "a"} b          | body must be one valid JSON object without repeated fields
            reject  | {"resolution": "a"}            | body only accepts reason, reason is required
            reject  | {"reason": ""}                 | reason length must be between 1 and 500
            reject  | []                             | body must be a JSON object
            """)
    void theBodyOfAClosingActionHasOnlyItsText(String action, String body, String errors) {
        Call call = Call.post("/incidents/inc-1/" + action, body).as(ADMIN_TOKEN);
        assertEquals(errors, errorOf(send(call).body()));
        assertEquals(List.of(), useCases.received());
    }

    private static String errorOf(String body) {
        return json(body).path("errors").valueStream()
                .map(error -> error.path("field").asText() + " " + error.path("message").asText())
                .reduce((one, other) -> one + ", " + other)
                .orElse("no errors in " + body);
    }
}
