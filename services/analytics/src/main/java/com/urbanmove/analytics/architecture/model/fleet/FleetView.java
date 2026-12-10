package com.urbanmove.analytics.architecture.model.fleet;

import java.time.Instant;
import java.util.List;

/** Instantánea actual del Data Mart `dm_fleet`. */
public record FleetView(
        Instant snapshotAt,
        Instant generatedAt,
        List<FleetStateBreakdown> items) {

    public FleetView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
