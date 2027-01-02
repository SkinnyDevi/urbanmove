package com.urbanmove.reservations.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** Tests unitarios de `RequestParser`, incluyendo la semántica entera JSON Schema en `parseExpireReservations`. */
final class RequestParserTest {

    private static final String KEY = "11111111-1111-4111-8111-111111111111";

    private final RequestParser parser = new RequestParser(new ObjectMapper());

    @Test
    void parseExpireReservationsAcceptsIntegralFloatsAndRejectsFractionalNumbersB8() {
        assertEquals(50, parser.parseExpireReservations(""));
        assertEquals(50, parser.parseExpireReservations("{}"));
        assertEquals(50, parser.parseExpireReservations("{\"maxBatchSize\":50}"));
        assertEquals(50, parser.parseExpireReservations("{\"maxBatchSize\":50.0}"));
        assertEquals(200, parser.parseExpireReservations("{\"maxBatchSize\":200.00}"));

        for (String invalid : new String[] {
                "{\"maxBatchSize\":50.5}",
                "{\"maxBatchSize\":0.0}",
                "{\"maxBatchSize\":201.0}",
                "{\"maxBatchSize\":\"50\"}",
                "{\"maxBatchSize\":true}",
                "{\"maxBatchSize\":null}"
        }) {
            ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseExpireReservations(invalid));
            assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        }
    }

    @Test
    void batchSizeOutOfRangeAndUnknownFieldsAreReportedTogether() {
        assertEquals(
                List.of(
                        new ApiProblem.FieldError("other", "unknown field"),
                        new ApiProblem.FieldError("maxBatchSize", "must be an integer between 1 and 200")),
                errorsOf(() -> parser.parseExpireReservations("{\"maxBatchSize\":201,\"other\":1}")));
    }

    @Test
    void cancellationReasonIsOptional() {
        for (String body : new String[] {null, "", "  ", "{}"}) {
            assertEquals(Optional.empty(), parser.parseCancelReservation("res-1", body, KEY).reason());
        }
        assertEquals(
                Optional.of(new CancellationReason("otro plan")),
                parser.parseCancelReservation("res-1", "{\"reason\":\" otro plan \"}", KEY).reason());
    }

    @Test
    void invalidCancellationBodiesKeepTheirMessages() {
        assertEquals(List.of(error("reason", "must be a string")), errorsOfCancel("{\"reason\":null}"));
        assertEquals(List.of(error("reason", "must be a string")), errorsOfCancel("{\"reason\":7}"));
        assertEquals(List.of(error("reason", "must not be blank")), errorsOfCancel("{\"reason\":\" \"}"));
        assertEquals(List.of(error("body", "must be a JSON object")), errorsOfCancel("[]"));
        assertEquals(List.of(error("body", "must be valid JSON")), errorsOfCancel("{"));
        assertEquals(
                List.of(error("other", "unknown field"), error("reason", "must be a string")),
                errorsOfCancel("{\"reason\":7,\"other\":1}"));
    }

    @Test
    void requiredVehicleIdTellsMissingNonTextAndMalformedApart() {
        assertEquals(List.of(error("vehicleId", "is required")), errorsOfCreate("{}"));
        assertEquals(List.of(error("vehicleId", "is required")), errorsOfCreate("{\"vehicleId\":null}"));
        assertEquals(List.of(error("vehicleId", "must be a string")), errorsOfCreate("{\"vehicleId\":7}"));
        assertEquals(
                List.of(error("vehicleId", "must match ^veh-[a-z0-9-]+$")), errorsOfCreate("{\"vehicleId\":\"x\"}"));
    }

    @Test
    void invalidPathIdentifiersNameTheirField() {
        assertEquals(new ReservationId("res-1"), parser.parseReservationId("res-1"));
        assertEquals(new VehicleId("veh-1"), parser.parseVehicleId("veh-1"));
        assertEquals(
                List.of(error("reservationId", "must match ^res-[a-z0-9-]+$")),
                errorsOf(() -> parser.parseReservationId("x")));
        assertEquals(
                List.of(error("vehicleId", "must match ^veh-[a-z0-9-]+$")), errorsOf(() -> parser.parseVehicleId("x")));
    }

    @Test
    void idempotencyKeyErrorsComeBeforeThoseOfTheBody() {
        assertEquals(
                List.of(error("Idempotency-Key", "is required"), error("vehicleId", "is required")),
                errorsOf(() -> parser.parseCreateReservation("{}", null)));
        assertEquals(
                List.of(
                        error("reservationId", "must match ^res-[a-z0-9-]+$"),
                        error("Idempotency-Key", "must be a valid UUID"),
                        error("body", "must be valid JSON")),
                errorsOf(() -> parser.parseCancelReservation("x", "{", "1-1-1-1-1")));
    }

    private Object errorsOfCancel(String body) {
        return errorsOf(() -> parser.parseCancelReservation("res-1", body, KEY));
    }

    private Object errorsOfCreate(String body) {
        return errorsOf(() -> parser.parseCreateReservation(body, KEY));
    }

    private static Object errorsOf(Executable request) {
        return assertThrows(ApiProblem.class, request).extensions().get("errors");
    }

    private static ApiProblem.FieldError error(String field, String message) {
        return new ApiProblem.FieldError(field, message);
    }
}
