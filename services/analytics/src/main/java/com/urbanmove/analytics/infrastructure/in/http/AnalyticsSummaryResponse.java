package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;

/** DTO de respuesta JSON para `GET /analytics/summary` conforme a `analytics.yaml`. */
public record AnalyticsSummaryResponse(
        String periodType,
        String period,
        String generatedAt,
        FleetSummaryDto fleet,
        UsersSummaryDto users,
        ReservationsSummaryDto reservations,
        RidesSummaryDto rides,
        MaintenanceSummaryDto maintenance,
        OperationsSummaryDto operations,
        DemandSummaryDto demand) {

    public static AnalyticsSummaryResponse from(AnalyticsSummary s) {
        return new AnalyticsSummaryResponse(
                s.periodType().name(),
                s.period().value(),
                s.generatedAt().toString(),
                new FleetSummaryDto(
                        s.fleet().totalVehicles(),
                        s.fleet().available(),
                        s.fleet().reserved(),
                        s.fleet().inUse(),
                        s.fleet().lowBattery(),
                        s.fleet().withdrawn(),
                        s.fleet().retired()),
                new UsersSummaryDto(
                        s.users().registeredUsersCount(),
                        s.users().activeUsersCount()),
                new ReservationsSummaryDto(
                        s.reservations().createdCount(),
                        s.reservations().expiredCount(),
                        s.reservations().cancelledCount(),
                        s.reservations().expirationRate(),
                        s.reservations().unusedRate()),
                new RidesSummaryDto(
                        s.rides().totalRidesCount(),
                        s.rides().avgDurationMinutes(),
                        s.rides().avgCostEur(),
                        s.rides().totalRevenueEur()),
                new MaintenanceSummaryDto(
                        s.maintenance().lowBatteryPendingCount(),
                        s.maintenance().withdrawnPendingCount(),
                        s.maintenance().completedOrdersCount(),
                        s.maintenance().mttrHours()),
                new OperationsSummaryDto(
                        s.operations().ordersCreatedCount(),
                        s.operations().ordersCompletedCount(),
                        s.operations().ordersPendingCount(),
                        s.operations().avgDelaySeconds()),
                new DemandSummaryDto(
                        s.demand().activeHotspotsCount(),
                        s.demand().totalDemandSignals()));
    }

    public record FleetSummaryDto(
            int totalVehicles,
            int available,
            int reserved,
            int inUse,
            int lowBattery,
            int withdrawn,
            int retired) {
    }

    public record UsersSummaryDto(int registeredUsersCount, int activeUsersCount) {
    }

    public record ReservationsSummaryDto(
            int createdCount,
            int expiredCount,
            int cancelledCount,
            double expirationRate,
            double unusedRate) {
    }

    public record RidesSummaryDto(
            int totalRidesCount,
            double avgDurationMinutes,
            double avgCostEur,
            double totalRevenueEur) {
    }

    public record MaintenanceSummaryDto(
            int lowBatteryPendingCount,
            int withdrawnPendingCount,
            int completedOrdersCount,
            double mttrHours) {
    }

    public record OperationsSummaryDto(
            int ordersCreatedCount,
            int ordersCompletedCount,
            int ordersPendingCount,
            double avgDelaySeconds) {
    }

    public record DemandSummaryDto(int activeHotspotsCount, int totalDemandSignals) {
    }
}
