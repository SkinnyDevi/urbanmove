package com.urbanmove.relocationengine.architecture.model.demand;

/**
 * Thresholds governing hotspot detection, surplus eligibility, and suggested relocation quantities.
 *
 * <p>A zone is a deficit hotspot when {@code availableAtEnd < hotspotMaxAvailable} and
 * {@code demandSignals > hotspotMinSignals}. Suggested quantities aim to bring the target zone up
 * to {@code targetAvailableVehicles} without draining a source zone below {@code surplusReserve}.
 */
public record DemandThresholds(
        int hotspotMaxAvailable,
        int hotspotMinSignals,
        int surplusMinAvailable,
        int targetAvailableVehicles,
        int surplusReserve) {

    public static final int DEFAULT_HOTSPOT_MAX_AVAILABLE = 3;
    public static final int DEFAULT_HOTSPOT_MIN_SIGNALS = 10;
    public static final int DEFAULT_SURPLUS_MIN_AVAILABLE = 6;
    public static final int DEFAULT_TARGET_AVAILABLE_VEHICLES = 7;
    public static final int DEFAULT_SURPLUS_RESERVE = 3;

    public static final DemandThresholds DEFAULT = new DemandThresholds(
            DEFAULT_HOTSPOT_MAX_AVAILABLE,
            DEFAULT_HOTSPOT_MIN_SIGNALS,
            DEFAULT_SURPLUS_MIN_AVAILABLE,
            DEFAULT_TARGET_AVAILABLE_VEHICLES,
            DEFAULT_SURPLUS_RESERVE);

    public DemandThresholds {
        if (hotspotMaxAvailable < 1)
            throw new IllegalArgumentException("hotspotMaxAvailable must be >= 1");
        if (hotspotMinSignals < 0)
            throw new IllegalArgumentException("hotspotMinSignals must be >= 0");
        if (surplusMinAvailable < 1)
            throw new IllegalArgumentException("surplusMinAvailable must be >= 1");
        if (targetAvailableVehicles < 1)
            throw new IllegalArgumentException("targetAvailableVehicles must be >= 1");
        if (surplusReserve < 0)
            throw new IllegalArgumentException("surplusReserve must be >= 0");
        if (surplusReserve >= surplusMinAvailable)
            throw new IllegalArgumentException("surplusReserve must be strictly less than surplusMinAvailable");
    }

    /** Returns a copy with updated target available vehicles and source zone surplus reserve. */
    public DemandThresholds withTargetAndReserve(int newTargetAvailableVehicles, int newSurplusReserve) {
        return new DemandThresholds(
                hotspotMaxAvailable,
                hotspotMinSignals,
                surplusMinAvailable,
                newTargetAvailableVehicles,
                newSurplusReserve);
    }
}
