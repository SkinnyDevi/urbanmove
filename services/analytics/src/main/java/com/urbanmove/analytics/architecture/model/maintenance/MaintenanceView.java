package com.urbanmove.analytics.architecture.model.maintenance;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;
import java.util.List;

/** Vista del Data Mart `dm_maintenance` para un periodo. */
public record MaintenanceView(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        List<MaintenanceMetrics> items) {

    public MaintenanceView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
