package com.urbanmove.analytics.architecture.model.operations;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;
import java.util.List;

/** Vista del Data Mart `dm_operations` para un periodo. */
public record OperationsView(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        List<OperationsMetrics> items) {

    public OperationsView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
