package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceReason;
import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceWork;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart.CompletedByWork;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart.MaintenanceMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart.WithdrawalsByReason;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Construye dm_maintenance por (periodType, period, zoneId, vehicleType). */
final class MaintenanceMartAggregator {

    private record BucketKey(ZoneId zoneId, VehicleType vehicleType) implements Comparable<BucketKey> {
        @Override
        public int compareTo(BucketKey other) {
            int cmp = zoneId.value().compareTo(other.zoneId.value());
            return cmp != 0 ? cmp : vehicleType.name().compareTo(other.vehicleType.name());
        }
    }

    private static final class PendingCounts {
        int lowBattery;
        int withdrawn;
    }

    private static final class Accumulator {
        int lowBatteryAlerts;
        int reasonLowBattery;
        int reasonBreakdown;
        int reasonExcessUsage;
        int reasonInspection;
        int reasonVandalism;
        int completedOrders;
        int workRecharge;
        int workRepair;
        int workInspection;
        long totalOutOfServiceSeconds;
    }

    List<MaintenanceMart> aggregate(
            List<TrustedEvent> sortedEvents,
            Map<VehicleId, VehicleTracker> finalFleet,
            Instant generatedAt) {
        Map<BucketKey, PendingCounts> pendingByBucket = countPendingByBucket(finalFleet);
        Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod = accumulateMaintenanceEvents(sortedEvents);
        ensureAllPeriodBuckets(byPeriod, pendingByBucket);
        return buildMaintenanceMarts(byPeriod, pendingByBucket, generatedAt);
    }

    private static Map<BucketKey, PendingCounts> countPendingByBucket(Map<VehicleId, VehicleTracker> finalFleet) {
        Map<BucketKey, PendingCounts> pendingByBucket = new HashMap<>();
        for (VehicleTracker tracker : finalFleet.values()) {
            if (!(tracker.lastKnownZone() instanceof ZoneId zoneId))
                continue;
            BucketKey bucketKey = new BucketKey(zoneId, tracker.vehicleType());
            if (tracker.state() == VehicleState.LOW_BATTERY)
                pendingByBucket.computeIfAbsent(bucketKey, ignored -> new PendingCounts()).lowBattery++;
            else if (isWithdrawnWorkflowState(tracker.state()))
                pendingByBucket.computeIfAbsent(bucketKey, ignored -> new PendingCounts()).withdrawn++;
        }
        return pendingByBucket;
    }

    private static boolean isWithdrawnWorkflowState(VehicleState state) {
        return state == VehicleState.WITHDRAWN
                || state == VehicleState.CHARGING
                || state == VehicleState.REPAIRING
                || state == VehicleState.READY_FOR_SERVICE;
    }

    private static Map<PeriodKey, Map<BucketKey, Accumulator>> accumulateMaintenanceEvents(
            List<TrustedEvent> sortedEvents) {
        Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey periodKey) -> periodKey.periodType().name())
                        .thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents)
            accumulateMaintenanceEvent(event, byPeriod);

        return byPeriod;
    }

    private static void accumulateMaintenanceEvent(
            TrustedEvent event,
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod) {
        Map<String, Object> payload = event.payload();
        switch (event.eventType()) {
            case "VehicleBatteryLow" -> {
                BucketKey bucketKey = zoneTypeBucket(payload);
                for (PeriodType periodType : PeriodType.values())
                    accumulator(byPeriod, PeriodKey.forInstant(periodType, event.timestamp()), bucketKey)
                            .lowBatteryAlerts++;
            }
            case "VehicleWithdrawnForMaintenance" -> recordWithdrawal(event, payload, byPeriod);
            case "VehicleReturnedToService" -> recordReturnToService(event, payload, byPeriod);
            default -> {
            }
        }
    }

    private static void recordWithdrawal(
            TrustedEvent event,
            Map<String, Object> payload,
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod) {
        BucketKey bucketKey = zoneTypeBucket(payload);
        MaintenanceReason reason = PayloadReader.maintenanceReason(payload, "reason");
        for (PeriodType periodType : PeriodType.values()) {
            Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(periodType, event.timestamp()), bucketKey);
            switch (reason) {
                case LOW_BATTERY -> acc.reasonLowBattery++;
                case BREAKDOWN -> acc.reasonBreakdown++;
                case EXCESS_USAGE -> acc.reasonExcessUsage++;
                case INSPECTION -> acc.reasonInspection++;
                case VANDALISM -> acc.reasonVandalism++;
            }
        }
    }

    private static void recordReturnToService(
            TrustedEvent event,
            Map<String, Object> payload,
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod) {
        BucketKey bucketKey = zoneTypeBucket(payload);
        List<MaintenanceWork> works = PayloadReader.maintenanceWorkList(payload, "workPerformed");
        long outSeconds = Math.max(0L, PayloadReader.requiredLong(payload, "outOfServiceSeconds"));
        for (PeriodType periodType : PeriodType.values()) {
            Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(periodType, event.timestamp()), bucketKey);
            acc.completedOrders++;
            acc.totalOutOfServiceSeconds += outSeconds;
            for (MaintenanceWork work : works)
                switch (work) {
                    case RECHARGE -> acc.workRecharge++;
                    case REPAIR -> acc.workRepair++;
                    case INSPECTION -> acc.workInspection++;
                }
        }
    }

    private static BucketKey zoneTypeBucket(Map<String, Object> payload) {
        return new BucketKey(
                PayloadReader.zoneId(payload, "zoneId"),
                PayloadReader.vehicleType(payload, "vehicleType"));
    }

    private static void ensureAllPeriodBuckets(
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod,
            Map<BucketKey, PendingCounts> pendingByBucket) {
        if (pendingByBucket.isEmpty())
            return;
        Map<BucketKey, Accumulator> allMap = byPeriod.computeIfAbsent(PeriodKey.all(), ignored -> new TreeMap<>());
        for (BucketKey bucketKey : pendingByBucket.keySet())
            allMap.computeIfAbsent(bucketKey, ignored -> new Accumulator());
    }

    private static List<MaintenanceMart> buildMaintenanceMarts(
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod,
            Map<BucketKey, PendingCounts> pendingByBucket,
            Instant generatedAt) {
        List<MaintenanceMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, Map<BucketKey, Accumulator>> entry : byPeriod.entrySet()) {
            List<MaintenanceMetrics> items = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<BucketKey, Accumulator> bucketEntry : entry.getValue().entrySet())
                items.add(toMaintenanceMetrics(
                        bucketEntry.getKey(),
                        bucketEntry.getValue(),
                        pendingByBucket.get(bucketEntry.getKey())));
            marts.add(new MaintenanceMart(entry.getKey(), generatedAt, items));
        }
        return marts;
    }

    private static MaintenanceMetrics toMaintenanceMetrics(
            BucketKey bucketKey,
            Accumulator accumulator,
            PendingCounts pending) {
        int lowPending = pending == null ? 0 : pending.lowBattery;
        int withdrawnPending = pending == null ? 0 : pending.withdrawn;
        double mttrSeconds = accumulator.completedOrders == 0
                ? 0.0
                : (double) accumulator.totalOutOfServiceSeconds / accumulator.completedOrders;
        double mttrHours = mttrSeconds / 3600.0;

        return new MaintenanceMetrics(
                bucketKey.zoneId(),
                bucketKey.vehicleType(),
                accumulator.lowBatteryAlerts,
                lowPending,
                withdrawnPending,
                new WithdrawalsByReason(
                        accumulator.reasonLowBattery,
                        accumulator.reasonBreakdown,
                        accumulator.reasonExcessUsage,
                        accumulator.reasonInspection,
                        accumulator.reasonVandalism),
                accumulator.completedOrders,
                new CompletedByWork(accumulator.workRecharge, accumulator.workRepair, accumulator.workInspection),
                accumulator.totalOutOfServiceSeconds,
                mttrSeconds,
                mttrHours);
    }

    private static Accumulator accumulator(
            Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod,
            PeriodKey periodKey,
            BucketKey bucketKey) {
        return byPeriod
                .computeIfAbsent(periodKey, ignored -> new TreeMap<>())
                .computeIfAbsent(bucketKey, ignored -> new Accumulator());
    }
}
