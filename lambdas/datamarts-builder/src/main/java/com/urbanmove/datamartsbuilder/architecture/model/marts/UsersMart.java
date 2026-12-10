package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;

/** Modelo del Data Mart dm_users (actividad por periodo y ranking sin PII). */
public record UsersMart(
        PeriodKey periodKey,
        Instant generatedAt,
        UsersSummary summary,
        List<UserMetrics> items) {

    public UsersMart {
        if (periodKey == null) {
            throw new IllegalArgumentException("periodKey must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        if (summary == null) {
            throw new IllegalArgumentException("summary must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public record UsersSummary(
            int registeredUsersCount,
            int activeUsersCount,
            int totalRidesCount,
            int totalCancellationsCount,
            int totalExpirationsCount) {

        public static final UsersSummary ZERO = new UsersSummary(0, 0, 0, 0, 0);

        public UsersSummary {
            if (registeredUsersCount < 0 || activeUsersCount < 0 || totalRidesCount < 0
                    || totalCancellationsCount < 0 || totalExpirationsCount < 0) {
                throw new IllegalArgumentException("user summary counts must be >= 0");
            }
        }
    }

    public record UserMetrics(
            UserId userId,
            UserRole role,
            int reservationsCount,
            int cancellationsCount,
            int expirationsCount,
            int ridesCount,
            long totalDurationSeconds,
            double totalDistanceKm,
            double totalSpendEur,
            boolean isActive,
            Instant lastActivityAt) {

        public UserMetrics {
            if (userId == null) {
                throw new IllegalArgumentException("userId must not be null");
            }

            if (role == null) {
                throw new IllegalArgumentException("role must not be null");
            }
			
            if (reservationsCount < 0 || cancellationsCount < 0 || expirationsCount < 0
                    || ridesCount < 0 || totalDurationSeconds < 0
                    || totalDistanceKm < 0 || totalSpendEur < 0) {
                throw new IllegalArgumentException("user metrics must be >= 0");
            }
        }
    }
}
