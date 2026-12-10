package com.urbanmove.analytics.architecture.model.demand;

/** Umbrales de detección de déficit/hotspot y superávit en `dm_demand`. */
public record DemandThresholds(
        int hotspotMaxAvailable,
        int hotspotMinSignals,
        int surplusMinAvailable) {

    public static final DemandThresholds DEFAULT = new DemandThresholds(3, 10, 6);

    public DemandThresholds {
        if (hotspotMaxAvailable < 0 || hotspotMinSignals < 0 || surplusMinAvailable < 4) {
            throw new IllegalArgumentException("Invalid demand thresholds");
        }
    }
}
