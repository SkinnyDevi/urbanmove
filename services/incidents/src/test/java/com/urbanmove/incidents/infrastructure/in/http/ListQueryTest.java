package com.urbanmove.incidents.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.persistence.Filters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Query de `GET /incidents` tal como llega por HTTP. */
class ListQueryTest extends ApiScenario {

    @BeforeEach
    void listNothing() {
        useCases.answerWith(new ListIncidents.Outcome.Listed(new IncidentPage(List.of(), Optional.empty())));
    }

    @Test
    void withoutQueryThereAreNoFiltersAndTheFirstFiftyAreListed() {
        assertEquals(new PageRequest(new Limit(50), Optional.empty()), pageOf("").page());
        assertEquals(Filters.NONE, pageOf("").filter());
        assertEquals(Filters.NONE, pageOf("?").filter());
    }

    @Test
    void everyFilterReachesTheUseCase() {
        IncidentFilter expected = new IncidentFilter(
                Set.of(State.OPEN, State.REJECTED),
                Optional.of(IncidentType.WithoutOrder.MISSING_VEHICLE),
                Optional.of(new VehicleId("veh-1")),
                Optional.of(new ZoneId("tafira")),
                Optional.of(new UserId("usr-1")),
                Optional.of(new UserId("usr-2")));
        ListIncidents.Query query = pageOf("?status=OPEN,REJECTED,OPEN&type=MISSING_VEHICLE&vehicleId=veh-1"
                + "&zoneId=tafira&userId=usr-1&technicianId=usr-2&limit=200&cursor=a%20b%2Fc");
        assertEquals(expected, query.filter());
        assertEquals(new PageRequest(new Limit(200), Optional.of("a b/c")), query.page());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            status=                 | status       | each status must be one of OPEN, IN_PROGRESS, RESOLVED, REJECTED
            status=OPEN,            | status       | each status must be one of OPEN, IN_PROGRESS, RESOLVED, REJECTED
            status=OPEN,%20REJECTED | status       | each status must be one of OPEN, IN_PROGRESS, RESOLVED, REJECTED
            status=open             | status       | each status must be one of OPEN, IN_PROGRESS, RESOLVED, REJECTED
            status=OPEN&status=OPEN | status       | must appear only once
            type=BROKEN             | type         | must be one of BREAKDOWN, LOCK_ISSUE, VANDALISM, MISSING_VEHICLE
            vehicleId=1             | vehicleId    | must match ^veh-[a-z0-9-]+$
            zoneId=TAFIRA           | zoneId       | must match ^[a-z0-9-]+$
            userId=svc-rides        | userId       | must match ^usr-[a-z0-9-]+$
            technicianId=%C3        | technicianId | must match ^usr-[a-z0-9-]+$
            limit=0                 | limit        | must be between 1 and 200
            limit=-1                | limit        | must be between 1 and 200
            limit=201               | limit        | must be between 1 and 200
            limit=                  | limit        | must be an integer between 1 and 200
            limit=05                | limit        | must be an integer between 1 and 200
            limit=1.0               | limit        | must be an integer between 1 and 200
            limit=99999999999       | limit        | must be an integer between 1 and 200
            limit=5&limit=6         | limit        | must appear only once
            """)
    void eachRuleIsReportedOnItsParameter(String query, String field, String message) {
        assertEquals(List.of(new FieldError(field, message)), errorsOf("?" + query));
    }

    @ParameterizedTest
    @ValueSource(strings = {"?private=x", "?Status=OPEN", "?=x"})
    void anUnknownParameterIsRejectedWithoutRepeatingIt(String query) {
        String accepted = "only accepts status, type, vehicleId, zoneId, userId, technicianId, limit, cursor";
        assertEquals(List.of(new FieldError("query", accepted)), errorsOf(query));
    }

    /** Javalin entrega sin valores un parámetro mal codificado, como `limit=%zz`. */
    @Test
    void anUnreadableValueIsNotTakenForAnAbsentOne() {
        QueryParameters query = new QueryParameters(Map.of("limit", List.of(), "status", List.of()));
        assertEquals(List.of("limit"), PageQuery.parse(query).errors().stream().map(FieldError::field).toList());
        assertEquals(List.of("status"), FilterQuery.parse(query).errors().stream().map(FieldError::field).toList());
    }

    @Test
    void everyErrorIsReportedTogether() {
        List<String> fields = errorsOf("?x=1&status=a&type=b&vehicleId=c&zoneId=D&userId=e&technicianId=f&limit=g")
                .stream()
                .map(FieldError::field)
                .toList();
        assertEquals(
                List.of("query", "status", "type", "vehicleId", "zoneId", "userId", "technicianId", "limit"), fields);
    }

    @Test
    void aCursorThatWasNotIssuedIsAFormatError() {
        useCases.answerWith(new ListIncidents.Outcome.InvalidCursor());
        FieldError expected = new FieldError("cursor", "must be the nextCursor of a previous page");
        assertEquals(List.of(expected), errorsOf("?cursor="));
    }

    private ListIncidents.Query pageOf(String query) {
        assertEquals(200, send(Call.get("/incidents" + query).as(USER_TOKEN)).statusCode());
        return (ListIncidents.Query) useCases.received().getLast();
    }

    private List<FieldError> errorsOf(String query) {
        JsonNode problem = assertProblem(
                400, "/problems/validation", send(Call.get("/incidents" + query).as(USER_TOKEN)));
        List<FieldError> errors = new ArrayList<>();
        problem.path("errors").forEach(error ->
                errors.add(new FieldError(error.path("field").asText(), error.path("message").asText())));
        return errors;
    }
}
