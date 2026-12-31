package com.urbanmove.incidents.contract;

import static com.urbanmove.incidents.contract.ServiceContract.INCIDENTS;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.infrastructure.in.http.ApiScenario;
import com.urbanmove.incidents.infrastructure.in.http.Call;
import com.urbanmove.incidents.infrastructure.in.http.Call.Operations;
import com.urbanmove.incidents.infrastructure.in.http.Tokens;
import com.urbanmove.incidents.unit.IncidentSamples;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Cada respuesta que declara el contrato de `/incidents`, provocada por HTTP y validada contra él. */
class IncidentsContractTest extends ApiScenario {

    private static final Incident INCIDENT = inProgress(new Queued(IncidentSamples.T0));
    private static final String ANYONE = Tokens.of("usr-0007", "user", "maintenance", "admin");

    /** Resultados del caso de uso de cada operación que llega a ejecutarse. */
    private static Stream<Arguments> outcomes() {
        return Stream.concat(queryAndReportOutcomes(), Operations.ALL.subList(3, 7).stream()
                .flatMap(action -> Stream.of(
                        arguments(action, 200, new PerformIncidentAction.Outcome.Applied(INCIDENT)),
                        arguments(action, 403, new PerformIncidentAction.Outcome.Forbidden()),
                        arguments(action, 404, new PerformIncidentAction.Outcome.NotFound(INCIDENT_ID)),
                        arguments(action, 409, new PerformIncidentAction.Outcome.InvalidTransition(
                                INCIDENT,
                                new ActionRejection(
                                        new StartAction(), ActionRejection.Cause.INCIDENT_STATE))),
                        arguments(action, 409, new PerformIncidentAction.Outcome.ConcurrentConflict()),
                        arguments(action, 409, new PerformIncidentAction.Outcome.IdempotencyKeyReused()))));
    }

    private static Stream<Arguments> queryAndReportOutcomes() {
        IncidentPage page = new IncidentPage(List.of(INCIDENT), Optional.of("next"));
        return Stream.of(
                arguments(Operations.REPORT, 201, new ReportIncident.Outcome.Reported(INCIDENT)),
                arguments(Operations.REPORT, 200, new ReportIncident.Outcome.Replayed(INCIDENT)),
                arguments(Operations.REPORT, 404, new ReportIncident.Outcome.VehicleNotFound(VEHICLE.vehicleId())),
                arguments(Operations.REPORT, 409, new ReportIncident.Outcome.IdempotencyKeyReused()),
                arguments(Operations.REPORT, 503, new ReportIncident.Outcome.AvailabilityUnavailable()),
                arguments(Operations.REPORT, 503, new ReportIncident.Outcome.ConcurrentConflict()),
                arguments(Operations.LIST, 200, new ListIncidents.Outcome.Listed(page)),
                arguments(Operations.GET, 200, new GetIncident.Outcome.Found(INCIDENT)),
                arguments(Operations.GET, 404, new GetIncident.Outcome.NotFound(INCIDENT_ID)));
    }

    @ParameterizedTest
    @MethodSource("outcomes")
    void eachOutcomeIsADeclaredResponse(Call operation, int status, Object outcome) {
        useCases.answerWith(outcome);
        assertDeclared(status, operation, send(operation.as(ANYONE)));
    }

    @Test
    void theRejectionsBeforeTheUseCaseAreDeclaredResponses() {
        for (int position = 0; position < Operations.ALL.size(); position++) {
            Call operation = Operations.ALL.get(position);
            assertDeclared(400, operation, send(Operations.INVALID.get(position).as(ANYONE)));
            assertDeclared(401, operation, send(operation));
            assertDeclared(403, operation, send(operation.as(Tokens.of("svc-rides", "admin"))));
        }
    }

    @Test
    void everyDeclaredResponseIsProvoked() {
        Set<String> provoked = outcomes()
                .map(Arguments::get)
                .map(row -> nameOf((Call) row[0]) + " " + row[1])
                .collect(Collectors.toCollection(TreeSet::new));
        for (Call operation : Operations.ALL) {
            List.of(400, 401, 403).forEach(status -> provoked.add(nameOf(operation) + " " + status));
        }
        Set<String> declared = new TreeSet<>(INCIDENTS.responses());
        declared.removeIf(response -> response.startsWith("GET /health "));
        assertEquals(declared, provoked);
    }

    private static void assertDeclared(int status, Call operation, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
        INCIDENTS.assertDeclares(operation.method(), pathOf(operation), response);
    }

    private static String nameOf(Call operation) {
        return operation.method() + " " + pathOf(operation);
    }

    private static String pathOf(Call operation) {
        return operation.path().replace(INCIDENT_ID.value(), "{incidentId}");
    }
}
