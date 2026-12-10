package com.urbanmove.reservations.architecture.model.reservation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.ParseResult;
import org.junit.jupiter.api.Test;

/** Tests de los value objects del subpaquete reservation y sus reglas de validación únicas (ADR-008 D5). */
final class ReservationValueObjectsTest {

    @Test
    void reservationIdValidatesPattern() {
        var valid = assertInstanceOf(ParseResult.Valid.class, ReservationId.parse("res-0123-abc"));
        assertEquals(new ReservationId("res-0123-abc"), valid.value());

        assertInstanceOf(ParseResult.Invalid.class, ReservationId.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, ReservationId.parse("res-"));
        assertInstanceOf(ParseResult.Invalid.class, ReservationId.parse("RES-0123"));
        assertInstanceOf(ParseResult.Invalid.class, ReservationId.parse("veh-0123"));
        assertThrows(IllegalArgumentException.class, () -> new ReservationId("bad"));
    }

    @Test
    void zoneIdValidatesSlugPattern() {
        var valid = assertInstanceOf(ParseResult.Valid.class, ZoneId.parse("las-canteras-1"));
        assertEquals(new ZoneId("las-canteras-1"), valid.value());

        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(""));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("Tafira"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("zona con espacio"));
        assertThrows(IllegalArgumentException.class, () -> new ZoneId("BAD"));
    }

    @Test
    void rideIdValidatesPatternAndMaxLengthAndFitsInSystemCompensationReason() {
        var valid = assertInstanceOf(ParseResult.Valid.class, RideId.parse("ride-0456"));
        assertEquals(new RideId("ride-0456"), valid.value());

        String maxLenRaw = "ride-" + "a".repeat(RideId.MAX_LENGTH - 5);
        assertEquals(RideId.MAX_LENGTH, maxLenRaw.length());
        var maxValid = assertInstanceOf(ParseResult.Valid.class, RideId.parse(maxLenRaw));
        RideId maxRideId = (RideId) maxValid.value();

        // Un carácter más del máximo debe rechazarse
        assertInstanceOf(ParseResult.Invalid.class, RideId.parse(maxLenRaw + "a"));
        assertThrows(IllegalArgumentException.class, () -> new RideId(maxLenRaw + "a"));

        // Garantía estática: prefijo más longitud máxima de RideId nunca supera CancellationReason.MAX_LENGTH (280)
        CancellationReason taken = CancellationReason.systemCompensationVehicleTaken(maxRideId);
        CancellationReason another = CancellationReason.systemCompensationAnotherVehicle(maxRideId);
        assertTrue(taken.value().length() <= CancellationReason.MAX_LENGTH);
        assertTrue(another.value().length() <= CancellationReason.MAX_LENGTH);

        assertInstanceOf(ParseResult.Invalid.class, RideId.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, RideId.parse("ride-"));
        assertInstanceOf(ParseResult.Invalid.class, RideId.parse("res-0456"));
        assertThrows(IllegalArgumentException.class, () -> new RideId("RIDE-1"));
    }

    @Test
    void cancellationReasonValidatesLengthAndBlocksReservedPrefixForUsers() {
        var validUser = assertInstanceOf(
                ParseResult.Valid.class, CancellationReason.parseUserReason("  He cambiado de planes  "));
        CancellationReason reason = (CancellationReason) validUser.value();
        assertEquals("He cambiado de planes", reason.value());
        assertFalse(reason.isSystemCompensation());

        assertInstanceOf(ParseResult.Invalid.class, CancellationReason.parseUserReason(null));
        assertInstanceOf(ParseResult.Invalid.class, CancellationReason.parseUserReason(""));
        assertInstanceOf(ParseResult.Invalid.class, CancellationReason.parseUserReason("   "));
        assertInstanceOf(ParseResult.Invalid.class, CancellationReason.parseUserReason("a".repeat(281)));
        assertInstanceOf(ParseResult.Valid.class, CancellationReason.parseUserReason("a".repeat(280)));

        // Prefijo reservado rechazado en parseUserReason (incluso con espacios previos)
        assertInstanceOf(
                ParseResult.Invalid.class,
                CancellationReason.parseUserReason("SYSTEM_COMPENSATION: spoofed"));
        assertInstanceOf(
                ParseResult.Invalid.class,
                CancellationReason.parseUserReason("   SYSTEM_COMPENSATION: spoofed"));

        // Pero permitido en parse (rehidratación desde DynamoDB) y fábricas del sistema
        assertInstanceOf(
                ParseResult.Valid.class,
                CancellationReason.parse("SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-1"));

        CancellationReason vehicleTaken = CancellationReason.systemCompensationVehicleTaken(new RideId("ride-99"));
        assertEquals("SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-99", vehicleTaken.value());
        assertTrue(vehicleTaken.isSystemCompensation());

        CancellationReason anotherVehicle = CancellationReason.systemCompensationAnotherVehicle(new RideId("ride-99"));
        assertEquals("SYSTEM_COMPENSATION: user started ride ride-99 on another vehicle", anotherVehicle.value());
        assertTrue(anotherVehicle.isSystemCompensation());
    }
}
