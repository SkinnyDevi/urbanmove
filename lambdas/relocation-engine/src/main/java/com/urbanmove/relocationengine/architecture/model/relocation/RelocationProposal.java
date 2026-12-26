package com.urbanmove.relocationengine.architecture.model.relocation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;

/** Relocation proposal emitted as the payload of a {@code DemandHotspotDetected} event. */
public record RelocationProposal(
        ZoneId targetZoneId,
        VehicleType vehicleType,
        TimeSlot timeSlot,
        int availableVehicles,
        int demandSignals,
        RelocationStrategyType strategy,
        ZoneId suggestedSourceZoneId,
        int suggestedQuantity) {

    public RelocationProposal {
        if (targetZoneId == null)
            throw new IllegalArgumentException("targetZoneId must not be null");
        if (vehicleType == null)
            throw new IllegalArgumentException("vehicleType must not be null");
        if (timeSlot == null)
            throw new IllegalArgumentException("timeSlot must not be null");
        if (strategy == null)
            throw new IllegalArgumentException("strategy must not be null");
        if (suggestedSourceZoneId == null)
            throw new IllegalArgumentException("suggestedSourceZoneId must not be null");
        if (targetZoneId.equals(suggestedSourceZoneId))
            throw new IllegalArgumentException("suggestedSourceZoneId must differ from targetZoneId");
        if (availableVehicles < 0)
            throw new IllegalArgumentException("availableVehicles must be >= 0");
        if (demandSignals < 0)
            throw new IllegalArgumentException("demandSignals must be >= 0");
        if (suggestedQuantity < 1)
            throw new IllegalArgumentException("suggestedQuantity must be >= 1");
    }
}
