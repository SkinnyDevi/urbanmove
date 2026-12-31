package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder.MISSING_VEHICLE;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.IncidentSamples.rejected;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static com.urbanmove.incidents.unit.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.http.RawHttp;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.unit.IncidentSamples;
import io.javalin.http.HttpStatus;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Textos y campos de los errores previstos, como en los ejemplos del contrato. */
class ApiProblemTest extends ApiScenario {

    private static final String ANYONE = Tokens.of("usr-0007", "user", "maintenance", "admin");

    private static Stream<Arguments> details() {
        String keyReused = "/problems/idempotency-key-reused, Idempotency key reused, ";
        String unavailable = "/problems/dependency-unavailable, Dependency unavailable, ";
        return Stream.of(
                arguments(Operations.REPORT, new ReportIncident.Outcome.VehicleNotFound(new VehicleId("veh-9999")),
                        "/problems/not-found, Not found, Vehicle veh-9999 was not found in availability."),
                arguments(Operations.REPORT, new ReportIncident.Outcome.IdempotencyKeyReused(),
                        keyReused + "Idempotency-Key was already used for a different operation or payload."),
                arguments(Operations.REPORT, new ReportIncident.Outcome.AvailabilityUnavailable(), unavailable
                        + "Dependency availability did not respond after retries; "
                        + "retry with the same Idempotency-Key."),
                arguments(Operations.REPORT, new ReportIncident.Outcome.ConcurrentConflict(), unavailable
                        + "The incident could not be stored because of concurrent writes; "
                        + "retry with the same Idempotency-Key."),
                arguments(Operations.GET, new GetIncident.Outcome.NotFound(INCIDENT_ID),
                        "/problems/not-found, Not found, Incident inc-0089 was not found."),
                arguments(Operations.GET, new GetIncident.Outcome.Forbidden(),
                        "/problems/forbidden, Forbidden, The caller is not allowed to perform this operation."),
                arguments(Operations.START, new PerformIncidentAction.Outcome.IdempotencyKeyReused(),
                        keyReused + "Idempotency-Key was already used for a different operation."),
                arguments(Operations.START, new PerformIncidentAction.Outcome.ConcurrentConflict(),
                        "/problems/concurrent-update, Concurrent update, "
                                + "Incident inc-0089 was modified concurrently; reload and retry."));
    }

    @ParameterizedTest
    @MethodSource("details")
    void eachFailureHasTheTextOfTheContract(Call operation, Object outcome, String expected) {
        useCases.answerWith(outcome);
        JsonNode problem = json(send(operation.as(ANYONE)).body());
        assertEquals(expected, String.join(
                ", ", problem.path("type").asText(), problem.path("title").asText(), problem.path("detail").asText()));
        assertEquals(operation.path(), problem.path("instance").asText());
        assertEquals(6, problem.size(), problem::toString);
    }

    @Test
    void onlyTheConflictOfWritesSaysWhenToRetry() {
        useCases.answerWith(new ReportIncident.Outcome.ConcurrentConflict());
        assertEquals(List.of("1"), send(Operations.REPORT.as(ANYONE)).headers().allValues("Retry-After"));
        useCases.answerWith(new ReportIncident.Outcome.AvailabilityUnavailable());
        assertEquals(List.of(), send(Operations.REPORT.as(ANYONE)).headers().allValues("Retry-After"));
    }

    /** Las transiciones ilegales salen del propio modelo, para no inventar combinaciones. */
    private static Stream<Arguments> illegalActions() {
        Incident linked = open(new Linked(IncidentSamples.ORDER_ID, 1));
        String retry = "Cannot perform action 'RETRY_RELAY' on ";
        return Stream.of(
                arguments(linked, new ResolveAction(IncidentSamples.RESOLUTION), "OPEN", "RESOLVE",
                        "Cannot perform action 'RESOLVE' on incident inc-0089 in state OPEN."),
                arguments(inProgress(new Queued(T0)), new StartAction(), "IN_PROGRESS", "START",
                        "Cannot perform action 'START' on incident inc-0089 in state IN_PROGRESS."),
                arguments(resolved(new Failed(5, ERROR)), new RejectAction(IncidentSamples.REASON),
                        "RESOLVED", "REJECT", "Cannot perform action 'REJECT' on incident inc-0089 in state RESOLVED."),
                arguments(resolved(new Linked(ORDER_ID, 1)), new RetryRelayAction(), "RESOLVED", "RETRY_RELAY",
                        retry + "closed incident inc-0089 in state RESOLVED."),
                arguments(rejected(new Failed(5, ERROR)), new RetryRelayAction(), "REJECTED", "RETRY_RELAY",
                        retry + "closed incident inc-0089 in state REJECTED."),
                arguments(linked, new RetryRelayAction(), "LINKED", "RETRY_RELAY",
                        retry + "incident inc-0089 while maintenanceRelayStatus is LINKED."),
                arguments(open(new Queued(T0)), new RetryRelayAction(), "PENDING", "RETRY_RELAY",
                        retry + "incident inc-0089 while maintenanceRelayStatus is PENDING."),
                arguments(new Open(report(MISSING_VEHICLE), new NotApplicable(), 1), new RetryRelayAction(),
                        "NOT_APPLICABLE", "RETRY_RELAY",
                        retry + "incident inc-0089 while maintenanceRelayStatus is NOT_APPLICABLE."));
    }

    @ParameterizedTest
    @MethodSource("illegalActions")
    void anIllegalActionSaysWhichStatePreventsIt(
            Incident current, IncidentAction action, String state, String name, String detail) {
        var rejected = (TransitionResult.Rejected<Incident, ActionRejection>)
                current.perform(action, IncidentSamples.ADMIN.userId(), T0);
        useCases.answerWith(new PerformIncidentAction.Outcome.InvalidTransition(current, rejected.rejection()));
        JsonNode problem =
                assertProblem(409, "/problems/invalid-state-transition", send(Operations.START.as(ANYONE)));
        assertEquals(state, problem.path("currentState").asText());
        assertEquals(name, problem.path("action").asText());
        assertEquals(detail, problem.path("detail").asText());
        assertEquals("Invalid state transition", problem.path("title").asText());
    }

    @Test
    void aFormatErrorNeverRepeatsWhatWasSent() {
        String secret = "my-private-text";
        String body = "{\"" + secret + "\": 1, \"reason\": [\"" + secret + "\"]}";
        Call call = Call.post("/incidents/" + secret + "/reject", body)
                .with("Idempotency-Key", secret)
                .as(ANYONE);
        HttpResponse<String> response = send(call);
        JsonNode problem = assertProblem(400, "/problems/validation", response);
        assertEquals("Request validation failed.", problem.path("detail").asText());
        assertEquals(
                List.of("Idempotency-Key", "incidentId", "body", "reason"),
                problem.path("errors").findValuesAsText("field"));
        assertFalse(problem.path("errors").toString().contains(secret));
    }

    /** Todo mal a la vez; la query va en otro orden que el de los errores. */
    private static Stream<Arguments> invalidRequests() {
        Call report = new Call(
                "POST", "/incidents", Map.of(), "{\"description\": \"\", \"type\": \"x\", \"vehicleId\": \"x\"}");
        Call list = Call.get("/incidents?cursor=a&cursor=b&limit=0&technicianId=x&userId=x&zoneId=X&vehicleId=x"
                + "&type=x&status=x&unknown=x");
        return Stream.of(
                arguments(report, List.of("Idempotency-Key", "vehicleId", "type", "description")),
                arguments(list, List.of(
                        "query", "status", "type", "vehicleId", "zoneId", "userId", "technicianId", "limit",
                        "cursor")));
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void theValidationErrorsKeepTheirOrder(Call call, List<String> fields) {
        JsonNode problem = assertProblem(400, "/problems/validation", send(call.as(ANYONE)));
        assertEquals(fields, problem.path("errors").findValuesAsText("field"));
    }

    /** Errores del protocolo HTTP, que no decide ninguna operación. */
    @Nested
    class ProtocolErrors {

        private static final String CLOSE = "Host: x\r\nConnection: close\r\n";

        @AutoClose
        private final CapturedLogs logs = CapturedLogs.of(IncidentsHttpApi.class.getPackage());

        @ParameterizedTest
        @ValueSource(strings = {"/", "/incident", "/incidents/inc-1/start/now", "/health/live"})
        void anUnknownPathIsNotFound(String path) {
            JsonNode problem = assertProblem(404, "/problems/not-found", send(Call.get(path)));
            assertEquals("Not found", problem.path("title").asText());
            assertEquals(path, problem.path("instance").asText());
        }

        @ParameterizedTest
        @CsvSource({
            "PUT, /incidents, 'GET, POST'",
            "DELETE, /incidents/inc-1, GET",
            "GET, /incidents/inc-1/start, POST",
            "POST, /health, GET",
            "OPTIONS, /incidents, 'GET, POST'"
        })
        void aKnownPathWithAnotherMethodIsNotAllowed(String method, String path, String allowed) {
            HttpResponse<String> response = send(new Call(method, path, Map.of(), ""));
            assertProblem(405, "/problems/method-not-allowed", response);
            assertEquals(List.of(allowed), response.headers().allValues("Allow"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"/health", "/incidents", "/incidents/inc-1"})
        void headIsNotAnsweredAsIfItHadWorked(String path) {
            HttpResponse<String> response = send(new Call("HEAD", path, Map.of(), ""));
            assertEquals(405, response.statusCode());
            assertEquals(List.of("GET"), response.headers().allValues("Allow"));
        }

        @Test
        void aBodyThatIsTooLargeIsRejectedWithoutReadingIt() {
            Call call = Call.post("/incidents", " ".repeat(1_000_001)).as(USER_TOKEN);
            assertProblem(413, "/problems/content-too-large", send(call));
        }

        @ParameterizedTest
        @CsvSource({
            "GET /incidents/%zz HTTP/1.1, 400, /problems/bad-request",
            "GET /incidents HTTP/9.9, 505, /problems/http-version-not-supported",
            "GARBAGE, 400, /problems/bad-request"
        })
        void aRequestThatDoesNotReachTheApiGetsAProblemToo(String line, int status, String type) throws Exception {
            RawHttp reply = RawHttp.exchange(server.port(), line + "\r\n" + CLOSE + "\r\n");
            JsonNode problem = json(reply.body());
            assertEquals(status + " " + type, reply.status() + " " + problem.path("type").asText());
            assertEquals("application/problem+json", reply.header("Content-Type").orElse(""));
            String correlationId = reply.header("X-Correlation-Id").orElseThrow();
            assertEquals(correlationId, UUID.fromString(correlationId).toString());
            assertEquals(correlationId, problem.path("correlationId").asText());
        }

        /** Si Jetty no llega a leer las cabeceras, como con `%zz`, no hay ninguno que devolver. */
        @ParameterizedTest
        @ValueSource(strings = {"GET /incidents/%C3 HTTP/1.1", "GET /incidents/{a} HTTP/1.1", "OPTIONS * HTTP/1.1"})
        void aRequestThatDoesNotReachTheApiKeepsItsCorrelationId(String line) throws Exception {
            RawHttp reply = RawHttp.exchange(
                    server.port(), line + "\r\nX-Correlation-Id: " + CORRELATION_ID + "\r\n" + CLOSE + "\r\n");
            assertEquals(CORRELATION_ID.toString(), reply.header("X-Correlation-Id").orElseThrow());
            assertEquals(CORRELATION_ID.toString(), json(reply.body()).path("correlationId").asText());
        }

        @Test
        void anUnreadableBodyIsAnErrorOfTheClient() throws Exception {
            RawHttp reply = RawHttp.exchange(server.port(), "POST /incidents HTTP/1.1\r\n" + CLOSE
                    + "Authorization: Bearer " + USER_TOKEN + "\r\nTransfer-Encoding: chunked\r\n\r\nZZ\r\nabc\r\n");
            assertEquals(400, reply.status());
            assertEquals("/problems/bad-request", json(reply.body()).path("type").asText());
            assertEquals(List.of(), logs.all());
        }

        @Test
        void aServerErrorAlwaysHasItsOwnType() {
            assertEquals(ApiProblem.internal(), ApiProblem.protocol(HttpStatus.INTERNAL_SERVER_ERROR));
        }
    }
}
