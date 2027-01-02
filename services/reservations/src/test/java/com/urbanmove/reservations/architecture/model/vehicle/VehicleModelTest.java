package com.urbanmove.reservations.architecture.model.vehicle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Tests de los value objects del subpaquete vehicle y de la proyección perezosa de VehicleHold. */
final class VehicleModelTest {

    @Test
    void vehicleIdValidatesPattern() {
        var valid = assertInstanceOf(ParseResult.Valid.class, VehicleId.parse("veh-0042"));
        assertEquals(new VehicleId("veh-0042"), valid.value());

        assertInstanceOf(ParseResult.Invalid.class, VehicleId.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, VehicleId.parse("veh-"));
        assertInstanceOf(ParseResult.Invalid.class, VehicleId.parse("VEH-0042"));
        assertThrows(IllegalArgumentException.class, () -> new VehicleId("bike-1"));
    }

    @Test
    void vehicleTypeParsesOnlyBikeAndScooter() {
        assertEquals(VehicleType.BIKE, assertInstanceOf(ParseResult.Valid.class, VehicleType.parse("BIKE")).value());
        assertEquals(
                VehicleType.SCOOTER, assertInstanceOf(ParseResult.Valid.class, VehicleType.parse("SCOOTER")).value());
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse("bike"));
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse("CAR"));
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse(null));
    }

    @Test
    void vehicleStateContainsAllNineOfficialStates() {
        assertEquals(9, VehicleState.values().length);
        for (VehicleState state : VehicleState.values()) {
            var parsed = assertInstanceOf(ParseResult.Valid.class, VehicleState.parse(state.name()));
            assertEquals(state, parsed.value());
        }
        assertInstanceOf(ParseResult.Invalid.class, VehicleState.parse("BROKEN"));
        assertInstanceOf(ParseResult.Invalid.class, VehicleState.parse(null));
    }

    @Test
    void vehicleHoldProjectsAsEmptyAtAndAfterExpiresAt() {
        VehicleId vehicleId = new VehicleId("veh-0042");
        Instant expiresAt = Instant.parse("2026-11-15T09:15:00.000Z");
        ActiveHold hold = new ActiveHold(
                vehicleId, new ReservationId("res-0123"), new UserId("usr-0007"), expiresAt);

        assertFalse(hold.isExpiredAt(expiresAt.minusMillis(1)));
        assertSame(hold, hold.projectIfExpired(expiresAt.minusMillis(1)));

        assertTrue(hold.isExpiredAt(expiresAt));
        EmptyHold projectedAtBoundary = assertInstanceOf(
                EmptyHold.class, hold.projectIfExpired(expiresAt));
        assertEquals(vehicleId, projectedAtBoundary.vehicleId());

        EmptyHold empty = new EmptyHold(vehicleId);
        assertSame(empty, empty.projectIfExpired(expiresAt.plusSeconds(60)));
    }
}
