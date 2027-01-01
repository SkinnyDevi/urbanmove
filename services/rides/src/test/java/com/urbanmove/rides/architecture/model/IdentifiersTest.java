package com.urbanmove.rides.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.rides.architecture.model.access.ServiceId;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Pruebas del formato de los seis identificadores de `rides`. */
final class IdentifiersTest {

    private record IdCase(
            String name,
            String pattern,
            String valid,
            List<String> invalid,
            Function<String, ParseResult<?>> parse,
            Function<String, Object> create) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<IdCase> identifiers() {
        return Stream.of(
                idCase("rideId", "^ride-[a-z0-9-]+$", "ride-0456", RideId::parse, RideId::new, "usr-0456"),
                idCase("userId", "^usr-[a-z0-9-]+$", "usr-0007", UserId::parse, UserId::new, "ride-0007"),
                idCase("reservationId", "^res-[a-z0-9-]+$", "res-0123",
                        ReservationId::parse, ReservationId::new, "ride-0123"),
                idCase("zoneId", "^[a-z0-9-]+$", "tafira", ZoneId::parse, ZoneId::new),
                idCase("vehicleId", "^veh-[a-z0-9-]+$", "veh-0042", VehicleId::parse, VehicleId::new, "res-0042"),
                idCase("serviceId", "^svc-[a-z0-9-]+$", "svc-billing", ServiceId::parse, ServiceId::new,
                        "usr-billing"));
    }

    private static IdCase idCase(
            String name,
            String pattern,
            String valid,
            Function<String, ParseResult<?>> parse,
            Function<String, Object> create,
            String... wrongPrefix) {
        List<String> invalid = new ArrayList<>(Arrays.asList(null, "", valid.toUpperCase()));
        invalid.addAll(List.of(wrongPrefix));
        return new IdCase(name, pattern, valid, invalid, parse, create);
    }

    @ParameterizedTest
    @MethodSource("identifiers")
    void parseAcceptsAValidValue(IdCase id) {
        assertEquals(new ParseResult.Valid<>(id.create().apply(id.valid())), id.parse().apply(id.valid()));
    }

    @ParameterizedTest
    @MethodSource("identifiers")
    void parseRejectsInvalidValuesWithTheExactReason(IdCase id) {
        for (String raw : id.invalid()) {
            assertEquals(new ParseResult.Invalid<>("must match " + id.pattern()), id.parse().apply(raw), raw);
        }
    }

    @ParameterizedTest
    @MethodSource("identifiers")
    void constructorRejectsInvalidValuesWithTheExactMessage(IdCase id) {
        for (String raw : id.invalid()) {
            var error = assertThrows(IllegalArgumentException.class, () -> id.create().apply(raw), raw);
            assertEquals("Invalid " + id.name() + ": must match " + id.pattern(), error.getMessage());
        }
    }
}
