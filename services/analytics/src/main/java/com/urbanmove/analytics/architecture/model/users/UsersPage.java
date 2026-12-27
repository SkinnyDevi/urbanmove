package com.urbanmove.analytics.architecture.model.users;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;
import java.util.List;

/** Página ordenada de métricas de usuarios (`dm_users`). */
public record UsersPage(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        UsersSummary summary,
        List<UserMetrics> items,
        String nextCursor) {

    public UsersPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
