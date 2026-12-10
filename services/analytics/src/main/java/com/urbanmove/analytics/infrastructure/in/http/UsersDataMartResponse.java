package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersPage;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/users` conforme a `dm_users.yaml`. */
public record UsersDataMartResponse(
        String nextCursor,
        String mart,
        String periodType,
        String period,
        String generatedAt,
        UsersSummaryDto summary,
        List<UserItemDto> items) {

    public static UsersDataMartResponse from(UsersPage page) {
        return new UsersDataMartResponse(
                page.nextCursor(),
                "dm_users",
                page.periodType().name(),
                page.period().value(),
                page.generatedAt().toString(),
                UsersSummaryDto.from(page.summary()),
                page.items().stream().map(UserItemDto::from).toList());
    }

    public record UsersSummaryDto(
            int registeredUsersCount,
            int activeUsersCount,
            int totalRidesCount,
            int totalCancellationsCount,
            int totalExpirationsCount) {

        static UsersSummaryDto from(UsersSummary s) {
            return new UsersSummaryDto(
                    s.registeredUsersCount(),
                    s.activeUsersCount(),
                    s.totalRidesCount(),
                    s.totalCancellationsCount(),
                    s.totalExpirationsCount());
        }
    }

    public record UserItemDto(
            String userId,
            String role,
            int reservationsCount,
            int cancellationsCount,
            int expirationsCount,
            int ridesCount,
            long totalDurationSeconds,
            double totalDistanceKm,
            double totalSpendEur,
            boolean isActive,
            String lastActivityAt) {

        static UserItemDto from(UserMetrics u) {
            return new UserItemDto(
                    u.userId().value(),
                    u.role().value(),
                    u.reservationsCount(),
                    u.cancellationsCount(),
                    u.expirationsCount(),
                    u.ridesCount(),
                    u.totalDurationSeconds(),
                    u.totalDistanceKm(),
                    u.totalSpendEur(),
                    u.isActive(),
                    u.lastActivityAt() != null ? u.lastActivityAt().toString() : null);
        }
    }
}
