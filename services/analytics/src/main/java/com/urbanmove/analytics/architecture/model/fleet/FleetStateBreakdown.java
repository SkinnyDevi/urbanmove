package com.urbanmove.analytics.architecture.model.fleet;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;

/** Desglose de flota por zona, tipo de vehículo y los 9 estados oficiales (`dm_fleet`). */
public record FleetStateBreakdown(
        ZoneRef zoneRef,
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
}
