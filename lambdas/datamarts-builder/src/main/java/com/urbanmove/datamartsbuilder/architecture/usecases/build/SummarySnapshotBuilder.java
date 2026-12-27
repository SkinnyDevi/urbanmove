package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Combina la instantánea actual de dm_fleet con los cortes periódicos de los otros 6 Data Marts. */
final class SummarySnapshotBuilder {

    List<SummarySnapshot> buildAll(
            FleetMart fleetMart,
            DemandMart demandByType,
            List<UsersMart> usersMarts,
            List<ReservationsMart> reservationsMarts,
            List<RidesMart> ridesMarts,
            List<MaintenanceMart> maintenanceMarts,
            List<OperationsMart> operationsMarts,
            Instant generatedAt) {

        SummarySnapshot.FleetSummary fleetSummary = summarizeFleet(fleetMart);
        Map<PeriodKey, UsersMart> usersByPeriod = mapByPeriod(usersMarts, UsersMart::periodKey);
        Map<PeriodKey, ReservationsMart> resByPeriod = mapByPeriod(reservationsMarts, ReservationsMart::periodKey);
        Map<PeriodKey, RidesMart> ridesByPeriod = mapByPeriod(ridesMarts, RidesMart::periodKey);
        Map<PeriodKey, MaintenanceMart> mntByPeriod = mapByPeriod(maintenanceMarts, MaintenanceMart::periodKey);
        Map<PeriodKey, OperationsMart> opsByPeriod = mapByPeriod(operationsMarts, OperationsMart::periodKey);

        Set<PeriodKey> allPeriods = new TreeSet<>(
                Comparator.comparing((PeriodKey periodKey) -> periodKey.periodType().name())
                        .thenComparing(PeriodKey::period));
        allPeriods.addAll(usersByPeriod.keySet());
        allPeriods.addAll(resByPeriod.keySet());
        allPeriods.addAll(ridesByPeriod.keySet());
        allPeriods.addAll(mntByPeriod.keySet());
        allPeriods.addAll(opsByPeriod.keySet());
        allPeriods.add(PeriodKey.all());

        List<SummarySnapshot> snapshots = new ArrayList<>(allPeriods.size());
        for (PeriodKey periodKey : allPeriods) {
            snapshots.add(new SummarySnapshot(
                    periodKey,
                    generatedAt,
                    fleetSummary,
                    summarizeUsers(usersByPeriod.get(periodKey)),
                    summarizeReservations(resByPeriod.get(periodKey)),
                    summarizeRides(ridesByPeriod.get(periodKey)),
                    summarizeMaintenance(mntByPeriod.get(periodKey)),
                    summarizeOperations(opsByPeriod.get(periodKey)),
                    summarizeDemand(demandByType, periodKey)));
        }
        return snapshots;
    }

    private static <T> Map<PeriodKey, T> mapByPeriod(
            List<T> marts, java.util.function.Function<T, PeriodKey> keyFn) {
        Map<PeriodKey, T> map = new HashMap<>();
        for (T mart : marts)
            map.put(keyFn.apply(mart), mart);

        return map;
    }

    private static SummarySnapshot.FleetSummary summarizeFleet(FleetMart mart) {
        int total = 0;
        int available = 0;
        int reserved = 0;
        int inUse = 0;
        int lowBattery = 0;
        int withdrawn = 0;
        int retired = 0;
        for (FleetMart.FleetStateBreakdown item : mart.items()) {
            total += item.totalCount();
            available += item.availableCount();
            reserved += item.reservedCount();
            inUse += item.inUseCount();
            lowBattery += item.lowBatteryCount();
            withdrawn += item.withdrawnCount();
            retired += item.retiredCount();
        }

        return new SummarySnapshot.FleetSummary(total, available, reserved, inUse, lowBattery, withdrawn, retired);
    }

    private static SummarySnapshot.UsersSummary summarizeUsers(UsersMart mart) {
        if (mart == null)
            return SummarySnapshot.UsersSummary.ZERO;

        return new SummarySnapshot.UsersSummary(
                mart.summary().registeredUsersCount(),
                mart.summary().activeUsersCount());
    }

    private static SummarySnapshot.ReservationsSummary summarizeReservations(ReservationsMart mart) {
        if (mart == null)
            return SummarySnapshot.ReservationsSummary.ZERO;

        int created = 0;
        int expired = 0;
        int cancelled = 0;
        for (ReservationsMart.ReservationMetrics metrics : mart.items()) {
            created += metrics.createdCount();
            expired += metrics.expiredCount();
            cancelled += metrics.cancelledCount();
        }

        double expirationRate = created == 0 ? 0.0 : Math.min(1.0, (double) expired / created);
        double unusedRate = created == 0 ? 0.0 : Math.min(1.0, (double) (expired + cancelled) / created);
        return new SummarySnapshot.ReservationsSummary(created, expired, cancelled, expirationRate, unusedRate);
    }

    private static SummarySnapshot.RidesSummary summarizeRides(RidesMart mart) {
        if (mart == null)
            return SummarySnapshot.RidesSummary.ZERO;

        int rides = 0;
        long totalDurationSeconds = 0;
        double totalRevenue = 0.0;
        for (RidesMart.RideMetrics metrics : mart.items()) {
            rides += metrics.ridesCount();
            totalDurationSeconds += metrics.totalDurationSeconds();
            totalRevenue += metrics.totalRevenueEur();
        }

        double avgDurationMinutes = rides == 0 ? 0.0 : (totalDurationSeconds / 60.0) / rides;
        double avgCostEur = rides == 0 ? 0.0 : totalRevenue / rides;
        return new SummarySnapshot.RidesSummary(rides, avgDurationMinutes, avgCostEur, totalRevenue);
    }

    private static SummarySnapshot.MaintenanceSummary summarizeMaintenance(MaintenanceMart mart) {
        if (mart == null)
            return SummarySnapshot.MaintenanceSummary.ZERO;

        int lowBatteryPending = 0;
        int withdrawnPending = 0;
        int completedOrders = 0;
        long totalOutSeconds = 0;
        for (MaintenanceMart.MaintenanceMetrics metrics : mart.items()) {
            lowBatteryPending += metrics.lowBatteryPendingCount();
            withdrawnPending += metrics.withdrawnPendingCount();
            completedOrders += metrics.completedOrdersCount();
            totalOutSeconds += metrics.totalOutOfServiceSeconds();
        }

        double mttrHours = completedOrders == 0 ? 0.0 : (totalOutSeconds / 3600.0) / completedOrders;
        return new SummarySnapshot.MaintenanceSummary(
                lowBatteryPending, withdrawnPending, completedOrders, mttrHours);
    }

    private static SummarySnapshot.OperationsSummary summarizeOperations(OperationsMart mart) {
        if (mart == null)
            return SummarySnapshot.OperationsSummary.ZERO;

        int created = 0;
        int completed = 0;
        int pending = 0;
        long totalDelay = 0;
        for (OperationsMart.OperationsMetrics metrics : mart.items()) {
            created += metrics.ordersCreatedCount();
            completed += metrics.ordersCompletedCount();
            pending += metrics.ordersPendingCount();
            totalDelay += metrics.totalDelaySeconds();
        }

        double avgDelay = completed == 0 ? 0.0 : (double) totalDelay / completed;
        return new SummarySnapshot.OperationsSummary(created, completed, pending, avgDelay);
    }

    private static SummarySnapshot.DemandSummary summarizeDemand(DemandMart demandByType, PeriodKey periodKey) {
        int hotspots = 0;
        int totalSignals = 0;
        for (DemandMart.DemandSlot slot : demandByType.items()) {
            if (periodKey.periodType() == PeriodType.ALL
                    || PeriodKey.forInstant(periodKey.periodType(), slot.start()).equals(periodKey)) {
                if (slot.hotspot())
                    hotspots++;
                totalSignals += slot.demandSignals();
            }
        }

        return new SummarySnapshot.DemandSummary(hotspots, totalSignals);
    }
}
