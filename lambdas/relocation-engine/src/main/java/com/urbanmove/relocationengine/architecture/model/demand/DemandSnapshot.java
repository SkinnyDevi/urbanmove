package com.urbanmove.relocationengine.architecture.model.demand;

import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;

import java.time.Instant;
import java.util.List;

/** Immutable snapshot of {@code dm_demand} slots for a single hourly evaluation window. */
public record DemandSnapshot(
        TimeSlot window,
        DemandThresholds thresholds,
        List<DemandSlot> slots,
        Instant generatedAt) {

    public DemandSnapshot {
        if (window == null)
            throw new IllegalArgumentException("window must not be null");
        if (thresholds == null)
            throw new IllegalArgumentException("thresholds must not be null");
        if (generatedAt == null)
            throw new IllegalArgumentException("generatedAt must not be null");
        slots = slots == null ? List.of() : List.copyOf(slots);
    }

    /** Returns {@code true} when this snapshot contains no demand slots. */
    public boolean isEmpty() {
        return slots.isEmpty();
    }

    /** Returns all demand slots matching the requested vehicle type. */
    public List<DemandSlot> slotsForVehicleType(VehicleType vehicleType) {
        return slots.stream()
                .filter(demandSlot -> demandSlot.vehicleType() == vehicleType)
                .toList();
    }
}
