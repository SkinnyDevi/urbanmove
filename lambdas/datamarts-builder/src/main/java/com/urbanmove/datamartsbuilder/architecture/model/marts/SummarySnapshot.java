package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;

/** Proyección precalculada del resumen ejecutivo para GET /analytics/summary. */
public record SummarySnapshot(
        PeriodKey periodKey,
        Instant generatedAt,
        FleetSummary fleet,
        UsersSummary users,
        ReservationsSummary reservations,
        RidesSummary rides,
        MaintenanceSummary maintenance,
        OperationsSummary operations,
        DemandSummary demand) {

    public SummarySnapshot {
        if (periodKey == null || generatedAt == null || fleet == null || users == null
                || reservations == null || rides == null || maintenance == null
                || operations == null || demand == null) {
            throw new IllegalArgumentException("SummarySnapshot components must not be null");
        }
    }

    public record FleetSummary(
            int totalVehicles,
            int available,
            int reserved,
            int inUse,
            int lowBattery,
            int withdrawn,
            int retired) {
        public static final FleetSummary ZERO = new FleetSummary(0, 0, 0, 0, 0, 0, 0);
    }

    public record UsersSummary(
            int registeredUsersCount,
            int activeUsersCount) {
        public static final UsersSummary ZERO = new UsersSummary(0, 0);
    }

    public record ReservationsSummary(
            int createdCount,
            int expiredCount,
            int cancelledCount,
            double expirationRate,
            double unusedRate) {
        public static final ReservationsSummary ZERO = new ReservationsSummary(0, 0, 0, 0.0, 0.0);
    }

    public record RidesSummary(
            int totalRidesCount,
            double avgDurationMinutes,
            double avgCostEur,
            double totalRevenueEur) {
        public static final RidesSummary ZERO = new RidesSummary(0, 0.0, 0.0, 0.0);
    }

    public record MaintenanceSummary(
            int lowBatteryPendingCount,
            int withdrawnPendingCount,
            int completedOrdersCount,
            double mttrHours) {
        public static final MaintenanceSummary ZERO = new MaintenanceSummary(0, 0, 0, 0.0);
    }

    public record OperationsSummary(
            int ordersCreatedCount,
            int ordersCompletedCount,
            int ordersPendingCount,
            double avgDelaySeconds) {
        public static final OperationsSummary ZERO = new OperationsSummary(0, 0, 0, 0.0);
    }

    public record DemandSummary(
            int activeHotspotsCount,
            int totalDemandSignals) {
        public static final DemandSummary ZERO = new DemandSummary(0, 0);
    }
}
