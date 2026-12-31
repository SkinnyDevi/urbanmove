package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.RawHttp;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.http.RequestParser.JsonFields;
import com.urbanmove.incidents.infrastructure.in.http.RequestParser.ReportBody;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed;
import com.urbanmove.incidents.infrastructure.in.http.parsing.Parsed.FieldError;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedErrors;
import com.urbanmove.incidents.infrastructure.in.http.parsing.ParsedValue;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Reglas del cuerpo de `POST /incidents` y lo que llega a cada caso de uso. */
class RequestParserTest {

    private static final String REQUIRED_FIELDS = """
            "vehicleId": "veh-1", "type": "BREAKDOWN", "description": "Broken.\"""";
    private static final FieldError NOT_AN_OBJECT = new FieldError("body", "must be a JSON object");
    private static final FieldError MALFORMED =
            new FieldError("body", "must be one valid JSON object without repeated fields");

    @Test
    void aCompleteReportIsRead() {
        assertEquals(
                valid(WithOrder.BREAKDOWN, Optional.of(new Location(28.5, -15))),
                parse("{" + REQUIRED_FIELDS + ", \"location\": {\"lat\": 28.5, \"lon\": -15}}"));
        assertEquals(
                valid(WithoutOrder.MISSING_VEHICLE, Optional.empty()),
                parse("{" + REQUIRED_FIELDS.replace("BREAKDOWN", "MISSING_VEHICLE") + "}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not json", "{", "{\"a\": 1} extra", "{} {}", "{\"a\": 1, \"a\": 2}", "{'a': 1}", "{\"a\": NaN}",
        "{} /** note */"
    })
    void aMalformedTextIsRejected(String body) {
        assertEquals(new ParsedErrors<>(List.of(MALFORMED)), parse(body));
    }

    @Test
    void aRepeatedFieldIsRejectedAtAnyDepth() {
        String repeated = "{" + REQUIRED_FIELDS + ", \"location\": {\"lat\": 1, \"lon\": 2, \"lat\": 3}}";
        assertEquals(new ParsedErrors<>(List.of(MALFORMED)), parse(repeated));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "null", "[]", "7", "\"text\""})
    void onlyAnObjectIsAccepted(String body) {
        assertEquals(new ParsedErrors<>(List.of(NOT_AN_OBJECT)), parse(body));
    }

    @ParameterizedTest
    @MethodSource("singleErrors")
    void eachRuleIsReportedOnItsField(String change, String replacement, String field, String message) {
        String body = "{" + REQUIRED_FIELDS + "}";
        assertEquals(
                new ParsedErrors<>(List.of(new FieldError(field, message))),
                parse(body.replace(change, replacement)));
    }

    private static Stream<Arguments> singleErrors() {
        String types = "must be one of BREAKDOWN, LOCK_ISSUE, VANDALISM, MISSING_VEHICLE";
        String length = "length must be between 1 and 1000";
        return Stream.of(
                arguments("\"vehicleId\": \"veh-1\",", "", "vehicleId", "is required"),
                arguments("\"veh-1\"", "null", "vehicleId", "must be a string"),
                arguments("\"veh-1\"", "7", "vehicleId", "must be a string"),
                arguments("veh-1", "VEH-1", "vehicleId", "must match ^veh-[a-z0-9-]+$"),
                arguments("\"type\": \"BREAKDOWN\",", "", "type", "is required"),
                arguments("\"BREAKDOWN\"", "[\"BREAKDOWN\"]", "type", "must be a string"),
                arguments("BREAKDOWN", "breakdown", "type", types),
                arguments(", \"description\": \"Broken.\"", "", "description", "is required"),
                arguments("\"Broken.\"", "true", "description", "must be a string"),
                arguments("Broken.", "", "description", length),
                arguments("Broken.", "a".repeat(1_001), "description", length),
                arguments("Broken.", "\\ud800", "description", "must be valid Unicode text"),
                arguments("{", "{\"status\": \"OPEN\",", "body",
                        "only accepts vehicleId, type, description, location"));
    }

    @Test
    void aDescriptionIsMeasuredInCharactersAndKeptAsItIs() {
        String longest = " \uD83D\uDEB2".repeat(500);
        ReportBody report = new ReportBody(
                new VehicleId("veh-1"),
                WithOrder.BREAKDOWN,
                new IncidentDescription(longest),
                Optional.empty());
        assertEquals(new ParsedValue<>(report), parse("{" + REQUIRED_FIELDS.replace("Broken.", longest) + "}"));
    }

    @ParameterizedTest
    @MethodSource("locationErrors")
    void aPresentLocationMustBeComplete(String location, List<FieldError> errors) {
        assertEquals(
                new ParsedErrors<>(errors), parse("{" + REQUIRED_FIELDS + ", \"location\": " + location + "}"));
    }

    private static Stream<Arguments> locationErrors() {
        FieldError notAnObject = new FieldError("location", "must be a JSON object");
        FieldError badLat = new FieldError("location.lat", "lat must be between -90 and 90");
        FieldError badLon = new FieldError("location.lon", "lon must be between -180 and 180");
        return Stream.of(
                arguments("null", List.of(notAnObject)),
                arguments("[1, 2]", List.of(notAnObject)),
                arguments("{\"lat\": 90.1, \"lon\": -180.1}", List.of(badLat, badLon)),
                arguments("{\"lat\": 1e400, \"lon\": 0}", List.of(badLat)),
                arguments("{}", List.of(
                        new FieldError("location.lat", "is required"),
                        new FieldError("location.lon", "is required"))),
                arguments("{\"lat\": \"1\", \"lon\": null, \"alt\": 3}", List.of(
                        new FieldError("location", "only accepts lat, lon"),
                        new FieldError("location.lat", "must be a number"),
                        new FieldError("location.lon", "must be a number"))));
    }

    private static Parsed<ReportBody> valid(IncidentType type, Optional<Location> location) {
        return new ParsedValue<>(
                new ReportBody(new VehicleId("veh-1"), type, new IncidentDescription("Broken."), location));
    }

    private static Parsed<ReportBody> parse(String body) {
        return JsonFields.read(body.getBytes(StandardCharsets.UTF_8)).then(ReportBody::parse);
    }

    /** Lo que recibe cada caso de uso, leído de la petición. */
    @Nested
    class Commands extends ApiScenario {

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
                    USER, new VehicleId("veh-0042"), WithOrder.BREAKDOWN,
                    new IncidentDescription("Broken brake."), Optional.of(new Location(28.0725, -15.4514)),
                    KEY, CORRELATION_ID);
            assertEquals(List.of(expected), useCases.received());
        }

        private static Stream<Arguments> actions() {
            return Stream.of(
                    arguments(Operations.START, new StartAction()),
                    arguments(Operations.RESOLVE, new ResolveAction(new Resolution("Fixed."))),
                    arguments(Operations.REJECT, new RejectAction(new RejectionReason("Duplicate."))));
        }

        @ParameterizedTest
        @MethodSource("actions")
        void anActionCarriesTheTechnicianTheIncidentAndTheKey(Call operation, IncidentAction action) {
            useCases.answerWith(new PerformIncidentAction.Outcome.Applied(open(new Queued(T0))));
            assertEquals(
                    200, send(operation.as(TECHNICIAN_TOKEN).with("Idempotency-Key", KEY.toString())).statusCode());
            assertEquals(
                    List.of(new PerformIncidentAction.Command(TECHNICIAN, INCIDENT_ID, action, KEY)),
                    useCases.received());
        }

        @Test
        void anAdministratorRelaunchesARelayAndAUserReadsAnIncident() {
            useCases.answerWith(new PerformIncidentAction.Outcome.Applied(open(new Queued(T0))));
            send(Operations.RETRY_RELAY.as(ADMIN_TOKEN));
            var command = (PerformIncidentAction.Command) useCases.received().getFirst();
            assertEquals(new RetryRelayAction(), command.action());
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
}
