package com.urbanmove.incidents.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.PageLimit;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Límites de textos, coordenadas y páginas. */
class ValueLimitsTest {

    private static final String EMOJI = "🚲";

    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    void textsAreMeasuredInCodePoints(
            int limit, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        for (String valid : new String[] {" ", "x".repeat(limit), EMOJI.repeat(limit)}) {
            assertEquals(new ParseResult.Valid<>(constructor.apply(valid)), parser.apply(valid));
        }
        for (String invalid : new String[] {null, "", "x".repeat(limit + 1), EMOJI.repeat(limit + 1)}) {
            assertInstanceOf(ParseResult.Invalid.class, parser.apply(invalid));
            assertThrows(IllegalArgumentException.class, () -> constructor.apply(invalid));
        }
    }

    private static Stream<Arguments> texts() {
        return Stream.of(
                text(1000, IncidentDescription::new, IncidentDescription::parse),
                text(1000, Resolution::new, Resolution::parse),
                text(500, RejectionReason::new, RejectionReason::parse));
    }

    private static Arguments text(
            int limit, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        return Arguments.of(limit, constructor, parser);
    }

    @ParameterizedTest
    @CsvSource({"90, 180", "-90, -180", "0, 0"})
    void coordinatesIncludeTheirLimits(double lat, double lon) {
        assertEquals(new ParseResult.Valid<>(new Location(lat, lon)), Location.parse(lat, lon));
    }

    @ParameterizedTest
    @CsvSource({"90.0001, 0", "-90.0001, 0", "0, 180.0001", "0, -180.0001", "NaN, 0", "0, NaN", "Infinity, 0"})
    void coordinatesOutsideTheirLimitsAreInvalid(double lat, double lon) {
        assertInstanceOf(ParseResult.Invalid.class, Location.parse(lat, lon));
        assertThrows(IllegalArgumentException.class, () -> new Location(lat, lon));
    }

    @Test
    void relayErrorsAreCutAtFiveHundredCodePoints() {
        assertEquals("x".repeat(500), new RelayError("x".repeat(500)).text());
        assertEquals("x".repeat(500), new RelayError("x".repeat(501)).text());
        assertEquals(EMOJI.repeat(500), new RelayError(EMOJI.repeat(501)).text());
        assertThrows(IllegalArgumentException.class, () -> new RelayError(" "));
    }

    @Test
    void pagesHaveBetweenOneAndTwoHundredItems() {
        assertEquals(new ParseResult.Valid<>(new PageLimit(1)), PageLimit.parse(1));
        assertEquals(new ParseResult.Valid<>(new PageLimit(200)), PageLimit.parse(200));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 201})
    void otherPageSizesAreInvalid(int limit) {
        assertInstanceOf(ParseResult.Invalid.class, PageLimit.parse(limit));
        assertThrows(IllegalArgumentException.class, () -> new PageLimit(limit));
    }

    @Test
    void aRoleSetIsNeverEmpty() {
        assertThrows(IllegalArgumentException.class, () -> new RoleSet(Set.of()));
    }
}
