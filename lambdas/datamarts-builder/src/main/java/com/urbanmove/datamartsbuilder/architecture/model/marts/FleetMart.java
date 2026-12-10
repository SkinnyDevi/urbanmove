package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;

/** Modelo del Data Mart dm_fleet (distribución de los 9 estados oficiales por zona y tipo). */
public record FleetMart(
        Instant snapshotAt,
        Instant generatedAt,
        List<FleetStateBreakdown> items) {

    public FleetMart {
        if (snapshotAt == null) {
            throw new IllegalArgumentException("snapshotAt must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public record FleetStateBreakdown(
            ZoneRef zoneId,
            VehicleType vehicleType,
            int availableCount,
            int reservedCount,
            int inUseCount,
            int lowBatteryCount,
            int withdrawnCount,
            int chargingCount,
            int repairingCount,
            int readyForServiceCount,
            int retiredCount,
            int totalCount,
            int activeFleetCount) {

        public FleetStateBreakdown {
            if (zoneId == null) {
                throw new IllegalArgumentException("zoneId must not be null (use ZoneRef.NONE)");
            }
			
            if (vehicleType == null) {
                throw new IllegalArgumentException("vehicleType must not be null");
            }
			
            if (availableCount < 0 || reservedCount < 0 || inUseCount < 0 || lowBatteryCount < 0
                    || withdrawnCount < 0 || chargingCount < 0 || repairingCount < 0
                    || readyForServiceCount < 0 || retiredCount < 0 || totalCount < 0
                    || activeFleetCount < 0) {
                throw new IllegalArgumentException("fleet counts must be >= 0");
            }
        }
    }
}
