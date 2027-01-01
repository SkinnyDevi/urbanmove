package com.urbanmove.reservations.infrastructure.out.persistence.item;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Tests de `RideItems`: el marcador y la lápida llevan el TTL numérico de DynamoDB. */
final class RideItemsTest {

    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00Z");

    @Test
    void activeRideAndRideEndedCarryNumericTtlExpiresAt() {
        Instant markerExp = T0.plusSeconds(86_400);
        Map<String, AttributeValue> rideItem = RideItems.activeRideItem(
                new RideStartedPlan.ActiveRideWrite(
                        new VehicleId("veh-1"), new RideId("ride-1"), new UserId("usr-1"), T0, markerExp));
        assertEquals(Long.toString(markerExp.getEpochSecond()), rideItem.get("expiresAt").n());

        Instant tombstoneExp = T0.plusSeconds(7 * 86_400);
        Map<String, AttributeValue> endedItem = RideItems.rideEndedItem(
                new RideId("ride-1"), new VehicleId("veh-1"), T0.plusSeconds(600), tombstoneExp);
        assertEquals(Long.toString(tombstoneExp.getEpochSecond()), endedItem.get("expiresAt").n());
    }
}
