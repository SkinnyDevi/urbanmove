package com.urbanmove.analytics.architecture.model.users;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.UserId;
import java.time.Instant;

/** Métricas agregadas de actividad de un usuario sin PII (`dm_users`). */
public record UserMetrics(
        UserId userId,
        Role role,
        int reservationsCount,
        int cancellationsCount,
        int expirationsCount,
        int ridesCount,
        long totalDurationSeconds,
        double totalDistanceKm,
        double totalSpendEur,
        boolean isActive,
        Instant lastActivityAt) {
}
