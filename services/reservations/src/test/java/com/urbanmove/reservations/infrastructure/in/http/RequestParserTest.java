package com.urbanmove.reservations.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.HttpStatus;
import org.junit.jupiter.api.Test;

/** Tests unitarios de `RequestParser`, incluyendo la semántica entera JSON Schema en `parseExpireReservations`. */
final class RequestParserTest {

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
}
