package com.urbanmove.profiles.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PatchField;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.infrastructure.in.http.ApiProblem.FieldError;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Tests unitarios de RequestParser: campos ausentes, null explícito, desconocidos y acumulación de errores. */
final class RequestParserTest {

    private final RequestParser parser = new RequestParser(new ObjectMapper());

    @Test
    void parsesAbsentFieldsAsUnchanged() {
        RequestParser.ParsedUpdate parsed = parser.parseUpdate("{\"version\": 3}");

        assertEquals(3L, parsed.expectedVersion());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().fullName());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().phone());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().preferredVehicleType());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().homeZoneId());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().notificationsEnabled());
    }

    @Test
    void parsesExplicitValuesForAllFields() {
        String json = """
                {
                  "version": 1,
                  "fullName": "  Laura Santana  ",
                  "phone": "+34 612 345 678",
                  "preferredVehicleType": "SCOOTER",
                  "homeZoneId": "tafira",
                  "notificationsEnabled": false
                }
                """;

        RequestParser.ParsedUpdate parsed = parser.parseUpdate(json);

        assertEquals(1L, parsed.expectedVersion());
        assertEquals(new PatchField.Set<>(new FullName("Laura Santana")), parsed.patch().fullName());
        assertEquals(new PatchField.Set<>(new PhoneNumber("+34 612 345 678")), parsed.patch().phone());
        assertEquals(new PatchField.Set<>(VehicleType.SCOOTER), parsed.patch().preferredVehicleType());
        assertEquals(new PatchField.Set<>(new ZoneId("tafira")), parsed.patch().homeZoneId());
        assertEquals(new PatchField.Set<>(false), parsed.patch().notificationsEnabled());
    }

    @Test
    void parsesExplicitNullAsClearForOptionalFields() {
        String json = """
                {
                  "version": 2,
                  "phone": null,
                  "preferredVehicleType": null,
                  "homeZoneId": null
                }
                """;

        RequestParser.ParsedUpdate parsed = parser.parseUpdate(json);

        assertEquals(2L, parsed.expectedVersion());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().fullName());
        assertInstanceOf(PatchField.Clear.class, parsed.patch().phone());
        assertInstanceOf(PatchField.Clear.class, parsed.patch().preferredVehicleType());
        assertInstanceOf(PatchField.Clear.class, parsed.patch().homeZoneId());
        assertInstanceOf(PatchField.Unchanged.class, parsed.patch().notificationsEnabled());
    }

    @Test
    void rejectsNullOnNonNullableFieldsAndAccumulatesAllErrorsTogether() {
        String json = """
                {
                  "version": 0,
                  "fullName": null,
                  "phone": "bad",
                  "preferredVehicleType": "CAR",
                  "homeZoneId": "INVALID ZONE",
                  "notificationsEnabled": null,
                  "unknownField": "nope",
                  "extra": 42
                }
                """;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseUpdate(json));

        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals("/problems/validation", problem.type());
        List<FieldError> errors = fieldErrors(problem);
        Set<String> fields = errors.stream().map(FieldError::field).collect(Collectors.toSet());
        assertEquals(
                Set.of(
                        "version",
                        "fullName",
                        "phone",
                        "preferredVehicleType",
                        "homeZoneId",
                        "notificationsEnabled",
                        "unknownField",
                        "extra"),
                fields);
        assertTrue(errors.stream().anyMatch(e -> "unknownField".equals(e.field()) && "unknown field".equals(e.message())));
    }

    @Test
    void rejectsMissingVersionAndWrongJsonTypes() {
        String json = """
                {
                  "fullName": 123,
                  "phone": true,
                  "preferredVehicleType": 99,
                  "homeZoneId": {},
                  "notificationsEnabled": "true"
                }
                """;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseUpdate(json));

        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        Set<String> fields = fieldErrors(problem).stream().map(FieldError::field).collect(Collectors.toSet());
        assertEquals(
                Set.of("version", "fullName", "phone", "preferredVehicleType", "homeZoneId", "notificationsEnabled"),
                fields);
    }

    @Test
    void rejectsNonIntegerVersionAndHandlesIntegralFloatsAndOutOfRangeNumbers() {
        ApiProblem fractional = assertThrows(ApiProblem.class, () -> parser.parseUpdate("{\"version\": 1.5}"));
        assertEquals(HttpStatus.BAD_REQUEST, fractional.status());
        assertEquals(List.of("version"), fieldErrors(fractional).stream().map(FieldError::field).toList());

        RequestParser.ParsedUpdate integralFloat = parser.parseUpdate("{\"version\": 1.0}");
        assertEquals(1L, integralFloat.expectedVersion());

        ApiProblem huge = assertThrows(
                ApiProblem.class,
                () -> parser.parseUpdate("{\"version\": 99999999999999999999999999999}"));
        assertEquals(HttpStatus.BAD_REQUEST, huge.status());
        assertEquals("version", fieldErrors(huge).get(0).field());
        assertEquals("must be a valid integer >= 1", fieldErrors(huge).get(0).message());
    }

    @Test
    void rejectsDuplicateJsonKeys() {
        ApiProblem dupVersion = assertThrows(
                ApiProblem.class, () -> parser.parseUpdate("{\"version\": 1, \"version\": 2}"));
        assertEquals(HttpStatus.BAD_REQUEST, dupVersion.status());
        assertEquals("/problems/validation", dupVersion.type());
        assertEquals("body", fieldErrors(dupVersion).get(0).field());

        ApiProblem dupField = assertThrows(
                ApiProblem.class,
                () -> parser.parseUpdate("{\"version\": 1, \"fullName\": \"A\", \"fullName\": \"B\"}"));
        assertEquals(HttpStatus.BAD_REQUEST, dupField.status());
    }

    @Test
    void rejectsNonObjectAndInvalidJsonBodies() {
        ApiProblem blank = assertThrows(ApiProblem.class, () -> parser.parseUpdate(""));
        assertEquals(HttpStatus.BAD_REQUEST, blank.status());
        assertEquals("must be a JSON object", fieldErrors(blank).get(0).message());

        ApiProblem array = assertThrows(ApiProblem.class, () -> parser.parseUpdate("[1,2]"));
        assertEquals(HttpStatus.BAD_REQUEST, array.status());
        assertEquals("must be a JSON object", fieldErrors(array).get(0).message());

        ApiProblem broken = assertThrows(ApiProblem.class, () -> parser.parseUpdate("{broken"));
        assertEquals(HttpStatus.BAD_REQUEST, broken.status());
        assertEquals("must be valid JSON", fieldErrors(broken).get(0).message());
    }

    @Test
    void parsesValidAndInvalidUserIdPathParameter() {
        assertEquals(new UserId("usr-0007"), parser.parseUserIdPath("usr-0007"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseUserIdPath("bad-id"));
        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals("/problems/validation", problem.type());
        List<FieldError> errors = fieldErrors(problem);
        assertEquals(1, errors.size());
        assertEquals("userId", errors.get(0).field());
        assertTrue(errors.get(0).message().contains("usr-"));
    }

    @SuppressWarnings("unchecked")
    private static List<FieldError> fieldErrors(ApiProblem problem) {
        return (List<FieldError>) problem.extensions().get("errors");
    }
}
