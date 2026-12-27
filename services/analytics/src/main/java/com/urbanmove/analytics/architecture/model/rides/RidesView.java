package com.urbanmove.analytics.architecture.model.rides;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;
import java.util.List;

/** Vista del Data Mart `dm_rides` para un periodo. */
public record RidesView(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        List<RideMetrics> items) {

    public RidesView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
