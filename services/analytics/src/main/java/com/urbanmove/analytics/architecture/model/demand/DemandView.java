package com.urbanmove.analytics.architecture.model.demand;

import java.time.Instant;
import java.util.List;

/** Vista consultada del Data Mart `dm_demand`. */
public record DemandView(
        DemandGrain grain,
        Instant generatedAt,
        DemandThresholds thresholds,
        List<DemandSlot> items) {

    public DemandView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
