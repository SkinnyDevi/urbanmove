package com.urbanmove.analytics.architecture.model.summary;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Instant;

/** Resumen consolidado de KPIs de los 7 Data Marts para `GET /analytics/summary`. */
public record AnalyticsSummary(
        PeriodType periodType,
        PeriodId period,
        Instant generatedAt,
        FleetSummary fleet,
        UsersSummary users,
        ReservationsSummary reservations,
        RidesSummary rides,
        MaintenanceSummary maintenance,
        OperationsSummary operations,
        DemandSummary demand) {

    public static AnalyticsSummary empty(PeriodType periodType, PeriodId period, Instant generatedAt) {
        return new AnalyticsSummary(
                periodType,
                period,
                generatedAt,
                new FleetSummary(0, 0, 0, 0, 0, 0, 0),
                new UsersSummary(0, 0),
                new ReservationsSummary(0, 0, 0, 0.0, 0.0),
                new RidesSummary(0, 0.0, 0.0, 0.0),
                new MaintenanceSummary(0, 0, 0, 0.0),
                new OperationsSummary(0, 0, 0, 0.0),
                new DemandSummary(0, 0));
    }

    public record FleetSummary(
            int totalVehicles,
            int available,
            int reserved,
            int inUse,
            int lowBattery,
            int withdrawn,
            int retired) {
    }

    public record UsersSummary(int registeredUsersCount, int activeUsersCount) {
    }

    public record ReservationsSummary(
            int createdCount,
            int expiredCount,
            int cancelledCount,
            double expirationRate,
            double unusedRate) {
    }

    public record RidesSummary(
            int totalRidesCount,
            double avgDurationMinutes,
            double avgCostEur,
            double totalRevenueEur) {
    }

    public record MaintenanceSummary(
            int lowBatteryPendingCount,
            int withdrawnPendingCount,
            int completedOrdersCount,
            double mttrHours) {
    }

    public record OperationsSummary(
            int ordersCreatedCount,
            int ordersCompletedCount,
            int ordersPendingCount,
            double avgDelaySeconds) {
    }

    public record DemandSummary(int activeHotspotsCount, int totalDemandSignals) {
    }
}
