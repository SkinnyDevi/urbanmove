package com.urbanmove.analytics.architecture.model.reservations;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;
import java.util.List;

/** Vista del Data Mart `dm_reservations` para un periodo. */
public record ReservationsView(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        List<ReservationMetrics> items) {

    public ReservationsView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
