package com.urbanmove.reservations.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Tests de `ReservationItems`: invariante sin `expiresAt` en RESERVATION#/HOLD, formato `.SSS` y retirada de `gsi1`. */
final class ReservationItemsTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00Z"); // sin milisegundos en entrada
    private static final Instant EXP = Instant.parse("2026-11-15T09:15:00Z");
    private static final UUID CORR = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @Test
    void reservationAndHoldItemsNeverContainDynamoTtlExpiresAtAndFormatFixedMillis() {
        ActiveReservation active = new ActiveReservation(
                new ReservationDetails(
                        new ReservationId("res-0123"), new VehicleId("veh-0042"), VehicleType.SCOOTER, new UserId("usr-0007"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), CORR),
                1L);

        Map<String, AttributeValue> resItem = ReservationItems.toItem(active);
        assertFalse(resItem.containsKey("expiresAt"), "RESERVATION# must never contain TTL attribute expiresAt");
        assertEquals("2026-11-15T09:00:00.000Z", resItem.get("reservedAt").s());
        assertEquals("2026-11-15T09:15:00.000Z", resItem.get("holdExpiresAt").s());
        assertEquals("ACTIVE_EXPIRATIONS", resItem.get("gsi1pk").s());
        assertEquals("2026-11-15T09:15:00.000Z#res-0123", resItem.get("gsi1sk").s());
        assertEquals("USER#usr-0007", resItem.get("gsi2pk").s());
        assertEquals("2026-11-15T09:00:00.000Z#res-0123", resItem.get("gsi2sk").s());
        assertEquals("RESERVATIONS#2026-11-15", resItem.get("gsi3pk").s());
        assertEquals("2026-11-15T09:00:00.000Z#res-0123", resItem.get("gsi3sk").s());
        assertEquals(active, ReservationItems.fromItem(resItem));

        Map<String, AttributeValue> vehHold = ReservationItems.vehicleHoldItem(active);
        assertFalse(vehHold.containsKey("expiresAt"), "VEHICLE#HOLD must never contain TTL attribute expiresAt");
        assertEquals("2026-11-15T09:15:00.000Z", vehHold.get("holdExpiresAt").s());

        Map<String, AttributeValue> usrHold = ReservationItems.userHoldItem(active);
        assertFalse(usrHold.containsKey("expiresAt"), "USER#HOLD must never contain TTL attribute expiresAt");
        assertEquals("2026-11-15T09:15:00.000Z", usrHold.get("holdExpiresAt").s());
    }

    @Test
    void closedStatesOmitGsi1KeysAndRoundTripCleanly() {
        CancelledReservation cancelled = new CancelledReservation(
                new ReservationDetails(
                        new ReservationId("res-1"), new VehicleId("veh-1"), VehicleType.BIKE, new UserId("usr-1"), new ZoneId("triana"),
                        new ReservationWindow(T0, EXP), CORR),
                2L, T0.plusSeconds(120), Optional.of(new CancellationReason("Changed plans")));
        Map<String, AttributeValue> cancelledItem = ReservationItems.toItem(cancelled);
        assertFalse(cancelledItem.containsKey("gsi1pk"));
        assertFalse(cancelledItem.containsKey("gsi1sk"));
        assertFalse(cancelledItem.containsKey("expiresAt"));
        assertTrue(cancelledItem.containsKey("gsi2pk"));
        assertEquals("RESERVATIONS#2026-11-15", cancelledItem.get("gsi3pk").s());
        assertEquals("2026-11-15T09:00:00.000Z#res-1", cancelledItem.get("gsi3sk").s());
        assertEquals(cancelled, ReservationItems.fromItem(cancelledItem));

        ExpiredReservation expired = new ExpiredReservation(
                new ReservationDetails(
                        new ReservationId("res-2"), new VehicleId("veh-2"), VehicleType.SCOOTER, new UserId("usr-2"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), CORR),
                2L, EXP);
        Map<String, AttributeValue> expiredItem = ReservationItems.toItem(expired);
        assertFalse(expiredItem.containsKey("gsi1pk"));
        assertFalse(expiredItem.containsKey("expiresAt"));
        assertEquals("RESERVATIONS#2026-11-15", expiredItem.get("gsi3pk").s());
        assertEquals(expired, ReservationItems.fromItem(expiredItem));

        ConvertedReservation converted = new ConvertedReservation(
                new ReservationDetails(
                        new ReservationId("res-3"), new VehicleId("veh-3"), VehicleType.SCOOTER, new UserId("usr-3"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), CORR),
                2L, T0.plusSeconds(300), new RideId("ride-0456"));
        Map<String, AttributeValue> convertedItem = ReservationItems.toItem(converted);
        assertFalse(convertedItem.containsKey("gsi1pk"));
        assertFalse(convertedItem.containsKey("expiresAt"));
        assertEquals("RESERVATIONS#2026-11-15", convertedItem.get("gsi3pk").s());
        assertEquals(converted, ReservationItems.fromItem(convertedItem));
    }

    @Test
    void activeRideAndRideEndedCarryNumericTtlExpiresAt() {
        Instant markerExp = T0.plusSeconds(86_400);
        Map<String, AttributeValue> rideItem = ReservationItems.activeRideItem(
                new RideStartedPlan.ActiveRideWrite(
                        new VehicleId("veh-1"), new RideId("ride-1"), new UserId("usr-1"), T0, markerExp));
        assertEquals(Long.toString(markerExp.getEpochSecond()), rideItem.get("expiresAt").n());

        Instant tombstoneExp = T0.plusSeconds(7 * 86_400);
        Map<String, AttributeValue> endedItem = ReservationItems.rideEndedItem(
                new RideId("ride-1"), new VehicleId("veh-1"), T0.plusSeconds(600), tombstoneExp);
        assertEquals(Long.toString(tombstoneExp.getEpochSecond()), endedItem.get("expiresAt").n());
    }
}
