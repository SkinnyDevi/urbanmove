package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Conversión y validación del enum VehicleType con Optional en fronteras opcionales. */
class VehicleTypeTest {

    @Test
    void parsesValidVehicleTypes() {
        assertEquals(Optional.of(VehicleType.BIKE), VehicleType.fromNullable("BIKE"));
        assertEquals(Optional.of(VehicleType.SCOOTER), VehicleType.fromNullable("SCOOTER"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void returnsEmptyForNullOrBlank(String raw) {
        assertEquals(Optional.empty(), VehicleType.fromNullable(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bike", "scooter", "SKATEBOARD", "CAR"})
    void rejectsUnknownVehicleTypes(String invalid) {
        assertThrows(IllegalArgumentException.class, () -> VehicleType.fromNullable(invalid));
    }
}
