package com.urbanmove.relocationengine.architecture.model.demand;

import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;

/** Single {@code ZONE_HOUR_TYPE} record from the {@code dm_demand} Data Mart. */
public record DemandSlot(
        TimeSlot timeSlot,
        ZoneId zoneId,
        VehicleType vehicleType,
        int availableAtEnd,
        int demandSignals,
        int reservationsCount,
        int directRidesCount,
        boolean hotspot,
        BalanceStatus balanceStatus) {

    public DemandSlot {
        if (timeSlot == null)
            throw new IllegalArgumentException("timeSlot must not be null");
        if (zoneId == null)
            throw new IllegalArgumentException("zoneId must not be null");
        if (vehicleType == null)
            throw new IllegalArgumentException("vehicleType must not be null");
        if (balanceStatus == null)
            throw new IllegalArgumentException("balanceStatus must not be null");
        if (availableAtEnd < 0 || demandSignals < 0 || reservationsCount < 0 || directRidesCount < 0)
            throw new IllegalArgumentException("demand counts must be >= 0");
    }

    /** Demand balance classification produced by {@code datamarts-builder}. */
    public enum BalanceStatus {
        DEFICIT,
        BALANCED,
        SURPLUS
    }

    /** Evaluates whether this slot qualifies as a deficit hotspot under the given thresholds. */
    public boolean isDeficitHotspot(DemandThresholds thresholds) {
        return availableAtEnd < thresholds.hotspotMaxAvailable()
                && demandSignals > thresholds.hotspotMinSignals();
    }

    /** Computes net surplus used for deterministic ranking of candidate source zones. */
    public int netSurplus() {
        return availableAtEnd - demandSignals;
    }
}
