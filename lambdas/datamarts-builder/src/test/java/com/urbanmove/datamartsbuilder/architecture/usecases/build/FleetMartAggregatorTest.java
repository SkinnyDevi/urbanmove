package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart.FleetStateBreakdown;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FleetMartAggregatorTest {

    private static final Instant SNAPSHOT = Instant.parse("2026-11-09T12:00:00Z");
    private static final Instant GENERATED = Instant.parse("2026-11-09T12:05:00Z");
    private static final ZoneId ZONE_A = new ZoneId("zone-a");

    @Test
    void emptyFleetProducesEmptyItemsList() {
        FleetMart mart = new FleetMartAggregator().aggregate(Map.of(), SNAPSHOT, GENERATED);
        assertEquals(SNAPSHOT, mart.snapshotAt());
        assertEquals(GENERATED, mart.generatedAt());
        assertTrue(mart.items().isEmpty());
    }

    @Test
    void groupsAllNineStatesFoldsWorkshopIntoWithdrawnAndSortsOrphanZoneNoneFirst() {
        Map<VehicleId, VehicleTracker> fleet = new LinkedHashMap<>();
        fleet.put(new VehicleId("veh-01"), tracker("veh-01", VehicleType.BIKE, VehicleState.AVAILABLE, ZONE_A));
        fleet.put(new VehicleId("veh-02"), tracker("veh-02", VehicleType.BIKE, VehicleState.RESERVED, ZONE_A));
        fleet.put(new VehicleId("veh-03"), tracker("veh-03", VehicleType.BIKE, VehicleState.IN_USE, ZONE_A));
        fleet.put(new VehicleId("veh-04"), tracker("veh-04", VehicleType.BIKE, VehicleState.LOW_BATTERY, ZONE_A));
        fleet.put(new VehicleId("veh-05"), tracker("veh-05", VehicleType.BIKE, VehicleState.WITHDRAWN, ZONE_A));
        fleet.put(new VehicleId("veh-06"), tracker("veh-06", VehicleType.BIKE, VehicleState.CHARGING, ZONE_A));
        fleet.put(new VehicleId("veh-07"), tracker("veh-07", VehicleType.BIKE, VehicleState.REPAIRING, ZONE_A));
        fleet.put(new VehicleId("veh-08"), tracker("veh-08", VehicleType.BIKE, VehicleState.READY_FOR_SERVICE, ZONE_A));
        fleet.put(new VehicleId("veh-09"), tracker("veh-09", VehicleType.BIKE, VehicleState.RETIRED, ZONE_A));
        fleet.put(new VehicleId("veh-99"), tracker("veh-99", VehicleType.SCOOTER, VehicleState.RETIRED, ZoneRef.NONE));

        FleetMart mart = new FleetMartAggregator().aggregate(fleet, SNAPSHOT, GENERATED);

        assertEquals(2, mart.items().size());

        FleetStateBreakdown orphan = mart.items().get(0);
        assertEquals(ZoneRef.NONE, orphan.zoneId());
        assertEquals(VehicleType.SCOOTER, orphan.vehicleType());
        assertEquals(1, orphan.retiredCount());
        assertEquals(1, orphan.totalCount());
        assertEquals(0, orphan.activeFleetCount());

        FleetStateBreakdown zoneABike = mart.items().get(1);
        assertEquals(ZONE_A, zoneABike.zoneId());
        assertEquals(VehicleType.BIKE, zoneABike.vehicleType());
        assertEquals(1, zoneABike.availableCount());
        assertEquals(1, zoneABike.reservedCount());
        assertEquals(1, zoneABike.inUseCount());
        assertEquals(1, zoneABike.lowBatteryCount());
        assertEquals(4, zoneABike.withdrawnCount());
        assertEquals(0, zoneABike.chargingCount());
        assertEquals(0, zoneABike.repairingCount());
        assertEquals(0, zoneABike.readyForServiceCount());
        assertEquals(1, zoneABike.retiredCount());
        assertEquals(9, zoneABike.totalCount());
        assertEquals(8, zoneABike.activeFleetCount());
    }

    private static VehicleTracker tracker(
            String id, VehicleType type, VehicleState state, ZoneRef zoneRef) {
        return new VehicleTracker(new VehicleId(id), type, state, zoneRef, false, null, SNAPSHOT);
    }
}
