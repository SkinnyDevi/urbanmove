package com.urbanmove.incidents.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Formato de los identificadores, igual en el constructor y en `parse`. */
class IdentifiersTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("identifiers")
    void acceptsItsFormat(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        assertEquals(new ParseResult.Valid<>(constructor.apply(valid)), parser.apply(valid));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("identifiers")
    void rejectsEverythingElse(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        String withoutLastPart = valid.substring(0, valid.indexOf('-') + 1);
        Stream<String> invalid = Stream.of(
                null, "", valid.toUpperCase(), valid + "\n", " " + valid, valid + "_", "x" + withoutLastPart + "ñ");
        invalid.forEach(raw -> {
            assertThrows(IllegalArgumentException.class, () -> constructor.apply(raw));
            assertInstanceOf(ParseResult.Invalid.class, parser.apply(raw));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("prefixed")
    void requiresThePrefixAndSomethingAfterIt(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        String prefix = valid.substring(0, valid.indexOf('-') + 1);
        assertInstanceOf(ParseResult.Invalid.class, parser.apply(prefix));
        assertInstanceOf(ParseResult.Invalid.class, parser.apply("other-0001"));
        assertThrows(IllegalArgumentException.class, () -> constructor.apply(prefix));
    }

    private static Stream<Arguments> prefixed() {
        return Stream.of(
                identifier("usr-0007", UserId::new, UserId::parse),
                identifier("svc-incidents", ServiceId::new, ServiceId::parse),
                identifier("veh-0042", VehicleId::new, VehicleId::parse),
                identifier("inc-0089", IncidentId::new, IncidentId::parse),
                identifier("mnt-0012", MaintenanceOrderId::new, MaintenanceOrderId::parse));
    }

    private static Stream<Arguments> identifiers() {
        return Stream.concat(prefixed(), Stream.of(identifier("mesa-y-lopez", ZoneId::new, ZoneId::parse)));
    }

    private static Arguments identifier(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        return Arguments.of(valid, constructor, parser);
    }
}
