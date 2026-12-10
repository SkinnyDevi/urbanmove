package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart.MaintenanceMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class MaintenanceMartAggregatorTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void handlesZeroCompletedOrdersAllReasonsAllWorksAndExactMttr() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                TestEvents.vehiclePurchased("p1", "2026-11-09T07:00:00Z", "veh-1", "BIKE", "zone-a"),
                TestEvents.vehiclePurchased("p2", "2026-11-09T07:01:00Z", "veh-2", "BIKE", "zone-a"),
                TestEvents.vehicleBatteryLow("b1", "2026-11-09T08:00:00Z", "veh-1", "BIKE", "zone-a"),
                TestEvents.vehicleWithdrawn("w1", "2026-11-09T08:05:00Z", "veh-1", "BIKE", "m-1", "LOW_BATTERY", "zone-a"),
                TestEvents.vehicleWithdrawn("w2", "2026-11-09T08:10:00Z", "veh-2", "BIKE", "m-2", "BREAKDOWN", "zone-a"),
                TestEvents.vehicleWithdrawn("w3", "2026-11-09T08:15:00Z", "veh-3", "BIKE", "m-3", "EXCESS_USAGE", "zone-a"),
                TestEvents.vehicleWithdrawn("w4", "2026-11-09T08:20:00Z", "veh-4", "BIKE", "m-4", "INSPECTION", "zone-a"),
                TestEvents.vehicleWithdrawn("w5", "2026-11-09T08:25:00Z", "veh-5", "BIKE", "m-5", "VANDALISM", "zone-a")));

        // Zero completed orders first -> mttrSeconds == 0.0
        List<MaintenanceMart> zeroCompletedMarts = new MaintenanceMartAggregator()
                .aggregate(events, Map.of(), GENERATED);
        MaintenanceMetrics zeroMetrics = metric(zeroCompletedMarts, new PeriodKey(PeriodType.DAY, "2026-11-09"), "zone-a", VehicleType.BIKE);
        assertEquals(1, zeroMetrics.lowBatteryAlertsCount());
        assertEquals(1, zeroMetrics.withdrawalsByReason().lowBattery());
        assertEquals(1, zeroMetrics.withdrawalsByReason().breakdown());
        assertEquals(1, zeroMetrics.withdrawalsByReason().excessUsage());
        assertEquals(1, zeroMetrics.withdrawalsByReason().inspection());
        assertEquals(1, zeroMetrics.withdrawalsByReason().vandalism());
        assertEquals(0, zeroMetrics.completedOrdersCount());
        assertEquals(0.0, zeroMetrics.mttrSeconds());
        assertEquals(0.0, zeroMetrics.mttrHours());

        // Add two completed orders across multiple work types + a retired vehicle that must not distort MTTR
        List<TrustedEvent> withCompletions = new java.util.ArrayList<>(events);
        withCompletions.add(TestEvents.vehicleReturned("r1", "2026-11-09T09:00:00Z", "veh-1", "BIKE", "m-1", List.of("RECHARGE", "INSPECTION"), "zone-a", 1800));
        withCompletions.add(TestEvents.vehicleReturned("r2", "2026-11-09T10:00:00Z", "veh-2", "BIKE", "m-2", List.of("REPAIR"), "zone-a", 5400));
        withCompletions.add(TestEvents.vehicleRetired("ret1", "2026-11-09T11:00:00Z", "veh-3", "BIKE"));

        Map<VehicleId, VehicleTracker> finalFleet = new LinkedHashMap<>();
        finalFleet.put(new VehicleId("veh-4"), new VehicleTracker(
                new VehicleId("veh-4"), VehicleType.BIKE, VehicleState.CHARGING, new ZoneId("zone-a"), false, GENERATED, GENERATED));
        finalFleet.put(new VehicleId("veh-6"), new VehicleTracker(
                new VehicleId("veh-6"), VehicleType.SCOOTER, VehicleState.LOW_BATTERY, new ZoneId("zone-b"), false, null, GENERATED));

        List<MaintenanceMart> completedMarts = new MaintenanceMartAggregator()
                .aggregate(EventOrdering.sort(withCompletions), finalFleet, GENERATED);

        // Verify all 4 period granularities exist
        assertEquals(4, completedMarts.size());
        MaintenanceMetrics dayA = metric(completedMarts, new PeriodKey(PeriodType.DAY, "2026-11-09"), "zone-a", VehicleType.BIKE);
        assertEquals(2, dayA.completedOrdersCount());
        assertEquals(1, dayA.completedByWork().recharge());
        assertEquals(1, dayA.completedByWork().repair());
        assertEquals(1, dayA.completedByWork().inspection());
        assertEquals(7200L, dayA.totalOutOfServiceSeconds());
        assertEquals(3600.0, dayA.mttrSeconds());
        assertEquals(1.0, dayA.mttrHours());
        assertEquals(1, dayA.withdrawnPendingCount());

        // Pending-only vehicle in zone-b with zero events still appears under PeriodKey.all()
        MaintenanceMetrics allB = metric(completedMarts, PeriodKey.all(), "zone-b", VehicleType.SCOOTER);
        assertEquals(1, allB.lowBatteryPendingCount());
        assertEquals(0, allB.withdrawnPendingCount());
        assertEquals(0, allB.completedOrdersCount());
    }

    private static MaintenanceMetrics metric(
            List<MaintenanceMart> marts, PeriodKey periodKey, String zoneId, VehicleType type) {
        return marts.stream()
                .filter(m -> m.periodKey().equals(periodKey))
                .flatMap(m -> m.items().stream())
                .filter(i -> i.zoneId().equals(new ZoneId(zoneId)) && i.vehicleType() == type)
                .findFirst()
                .orElseThrow();
    }
}
