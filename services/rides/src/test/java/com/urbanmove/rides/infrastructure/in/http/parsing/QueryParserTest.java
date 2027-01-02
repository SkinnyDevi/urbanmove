package com.urbanmove.rides.infrastructure.in.http.parsing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.infrastructure.in.http.answer.ApiProblem;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class QueryParserTest {

    @Test
    void eachParameterReachesItsOwnFilter() {
        var query = parse(Map.of(
                "status", "ACTIVE, FINISHED",
                "userId", "usr-0007",
                "vehicleId", "veh-0042",
                "originZoneId", "tafira",
                "destinationZoneId", "mesa-y-lopez",
                "limit", "20",
                "cursor", "abc"));

        assertEquals(
                new RideFilter(
                        Set.of(RideFilter.State.ACTIVE, RideFilter.State.FINISHED),
                        Optional.of(new UserId("usr-0007")),
                        Optional.of(new VehicleId("veh-0042")),
                        Optional.of(new ZoneId("tafira")),
                        Optional.of(new ZoneId("mesa-y-lopez"))),
                query.filter());
        assertEquals(new PageRequest(20, Optional.of("abc")), query.page());
    }

    @Test
    void withoutParametersNothingIsFilteredAndTheDefaultPageIsUsed() {
        var query = parse(Map.of());

        assertEquals(
                new RideFilter(Set.of(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()),
                query.filter());
        assertEquals(new PageRequest(QueryParser.DEFAULT_LIMIT, Optional.empty()), query.page());
    }

    @Test
    void everyInvalidParameterIsReportedTogether() {
        assertEquals(
                List.of("status", "userId", "vehicleId", "originZoneId", "destinationZoneId", "limit", "cursor"),
                invalidFields(Map.of(
                        "status", "PAUSED",
                        "userId", " ",
                        "vehicleId", " ",
                        "originZoneId", " ",
                        "destinationZoneId", " ",
                        "limit", "many",
                        "cursor", " ")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "200"})
    void limitAcceptsItsBounds(String limit) {
        assertEquals(Integer.parseInt(limit), parse(Map.of("limit", limit)).page().limit());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "201", "-1", "1.5", "", "99999999999"})
    void limitRejectsAnythingElse(String limit) {
        assertEquals(List.of("limit"), invalidFields(Map.of("limit", limit)));
    }

    private static QueryParser.ParsedListQuery parse(Map<String, String> params) {
        return QueryParser.parseListQuery(params::get);
    }

    private static List<String> invalidFields(Map<String, String> params) {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> parse(params));
        return ((List<?>) problem.extensions().get("errors"))
                .stream().map(error -> ((ApiProblem.FieldError) error).field()).toList();
    }
}
