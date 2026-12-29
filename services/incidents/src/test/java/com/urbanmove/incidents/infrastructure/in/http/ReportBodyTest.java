package com.urbanmove.incidents.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Reglas del cuerpo de `POST /incidents`. */
class ReportBodyTest {

    private static final String REQUIRED_FIELDS = """
            "vehicleId": "veh-1", "type": "BREAKDOWN", "description": "Broken.\"""";
    private static final FieldError NOT_AN_OBJECT = new FieldError("body", "must be a JSON object");
    private static final FieldError MALFORMED =
            new FieldError("body", "must be one valid JSON object without repeated fields");

    @Test
    void aCompleteReportIsRead() {
        assertEquals(
                valid(IncidentType.WithOrder.BREAKDOWN, Optional.of(new Location(28.5, -15))),
                parse("{" + REQUIRED_FIELDS + ", \"location\": {\"lat\": 28.5, \"lon\": -15}}"));
        assertEquals(
                valid(IncidentType.WithoutOrder.MISSING_VEHICLE, Optional.empty()),
                parse("{" + REQUIRED_FIELDS.replace("BREAKDOWN", "MISSING_VEHICLE") + "}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not json", "{", "{\"a\": 1} extra", "{} {}", "{\"a\": 1, \"a\": 2}", "{'a': 1}", "{\"a\": NaN}",
        "{} /** note */"
    })
    void aMalformedTextIsRejected(String body) {
        assertEquals(new Parsed.Invalid<>(List.of(MALFORMED)), parse(body));
    }

    @Test
    void aRepeatedFieldIsRejectedAtAnyDepth() {
        String repeated = "{" + REQUIRED_FIELDS + ", \"location\": {\"lat\": 1, \"lon\": 2, \"lat\": 3}}";
        assertEquals(new Parsed.Invalid<>(List.of(MALFORMED)), parse(repeated));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "null", "[]", "7", "\"text\""})
    void onlyAnObjectIsAccepted(String body) {
        assertEquals(new Parsed.Invalid<>(List.of(NOT_AN_OBJECT)), parse(body));
    }

    @ParameterizedTest
    @MethodSource("singleErrors")
    void eachRuleIsReportedOnItsField(String change, String replacement, String field, String message) {
        String body = "{" + REQUIRED_FIELDS + "}";
        assertEquals(
                new Parsed.Invalid<>(List.of(new FieldError(field, message))),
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
                IncidentType.WithOrder.BREAKDOWN,
                new IncidentDescription(longest),
                Optional.empty());
        assertEquals(new Parsed.Valid<>(report), parse("{" + REQUIRED_FIELDS.replace("Broken.", longest) + "}"));
    }

    @ParameterizedTest
    @MethodSource("locationErrors")
    void aPresentLocationMustBeComplete(String location, List<FieldError> errors) {
        assertEquals(
                new Parsed.Invalid<>(errors), parse("{" + REQUIRED_FIELDS + ", \"location\": " + location + "}"));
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
        return new Parsed.Valid<>(
                new ReportBody(new VehicleId("veh-1"), type, new IncidentDescription("Broken."), location));
    }

    private static Parsed<ReportBody> parse(String body) {
        return JsonFields.read(body.getBytes(StandardCharsets.UTF_8)).then(ReportBody::parse);
    }
}
