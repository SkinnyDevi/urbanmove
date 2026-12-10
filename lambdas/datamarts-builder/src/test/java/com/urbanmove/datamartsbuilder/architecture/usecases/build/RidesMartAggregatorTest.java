package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart.RideMetrics;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RidesMartAggregatorTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void ignoresNonRideFinishedEvents() {
        List<TrustedEvent> nonRides = List.of(
                TestEvents.vehiclePurchased("p1", "2026-11-09T08:00:00Z", "veh-1", "BIKE", "zone-a"),
                TestEvents.rideStarted("s1", "2026-11-09T08:05:00Z", "ride-1", "veh-1", "BIKE", "usr-1", null, "zone-a", "2026-11-09T08:05:00Z"));
        assertTrue(new RidesMartAggregator().aggregate(nonRides, GENERATED).isEmpty());
    }

    @Test
    void computesAllSixTimeSlotsNullableDistancesAndExactAverages() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                // 00-06
                TestEvents.rideFinished("f1", "2026-11-09T02:10:00Z", "r1", "veh-1", "BIKE", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T02:00:00Z", "2026-11-09T02:10:00Z", 600, null, 2.0),
                // 06-10 (two rides on same OD/slot/type, only one with distanceKm -> avgDistanceKm divides by 1)
                TestEvents.rideFinished("f2", "2026-11-09T07:10:00Z", "r2", "veh-1", "BIKE", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T07:00:00Z", "2026-11-09T07:10:00Z", 600, 3.0, 2.5),
                TestEvents.rideFinished("f3", "2026-11-09T08:20:00Z", "r3", "veh-2", "BIKE", "usr-2",
                        "zone-a", "zone-b", "2026-11-09T08:00:00Z", "2026-11-09T08:20:00Z", 1200, null, 4.5),
                // 10-14
                TestEvents.rideFinished("f4", "2026-11-09T11:15:00Z", "r4", "veh-1", "SCOOTER", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T11:00:00Z", "2026-11-09T11:15:00Z", 900, 4.0, 3.0),
                // 14-18
                TestEvents.rideFinished("f5", "2026-11-09T15:10:00Z", "r5", "veh-1", "BIKE", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T15:00:00Z", "2026-11-09T15:10:00Z", 600, 2.0, 2.0),
                // 18-22
                TestEvents.rideFinished("f6", "2026-11-09T19:10:00Z", "r6", "veh-1", "BIKE", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T19:00:00Z", "2026-11-09T19:10:00Z", 600, 2.0, 2.0),
                // 22-24
                TestEvents.rideFinished("f7", "2026-11-09T23:10:00Z", "r7", "veh-1", "BIKE", "usr-1",
                        "zone-a", "zone-b", "2026-11-09T23:00:00Z", "2026-11-09T23:10:00Z", 600, 2.0, 2.0)));

        List<RidesMart> marts = new RidesMartAggregator().aggregate(events, GENERATED);
        assertEquals(4, marts.size());

        RidesMart dayMart = marts.stream()
                .filter(m -> m.periodKey().equals(new PeriodKey(PeriodType.DAY, "2026-11-09")))
                .findFirst()
                .orElseThrow();

        assertEquals(6, dayMart.items().size());

        RideMetrics slot00 = slot(dayMart, "00-06", VehicleType.BIKE);
        assertNull(slot00.totalDistanceKm());
        assertNull(slot00.avgDistanceKm());

        RideMetrics slot06 = slot(dayMart, "06-10", VehicleType.BIKE);
        assertEquals(2, slot06.ridesCount());
        assertEquals(1800L, slot06.totalDurationSeconds());
        assertEquals(900.0, slot06.avgDurationSeconds());
        assertEquals(15.0, slot06.avgDurationMinutes());
        assertEquals(3.0, slot06.totalDistanceKm());
        assertEquals(3.0, slot06.avgDistanceKm());
        assertEquals(7.0, slot06.totalRevenueEur());
        assertEquals(3.5, slot06.avgCostEur());

        assertEquals(1, slot(dayMart, "10-14", VehicleType.SCOOTER).ridesCount());
        assertEquals(1, slot(dayMart, "14-18", VehicleType.BIKE).ridesCount());
        assertEquals(1, slot(dayMart, "18-22", VehicleType.BIKE).ridesCount());
        assertEquals(1, slot(dayMart, "22-24", VehicleType.BIKE).ridesCount());
    }

    private static RideMetrics slot(RidesMart mart, String slotLabel, VehicleType type) {
        return mart.items().stream()
                .filter(i -> i.originZoneId().equals(new ZoneId("zone-a"))
                        && i.destinationZoneId().equals(new ZoneId("zone-b"))
                        && i.timeSlotLabel().equals(slotLabel)
                        && i.vehicleType() == type)
                .findFirst()
                .orElseThrow();
    }
}
