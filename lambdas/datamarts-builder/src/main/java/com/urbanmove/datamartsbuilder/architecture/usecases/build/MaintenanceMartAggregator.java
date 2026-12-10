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

        Map<BucketKey, PendingCounts> pendingByBucket = new HashMap<>();
        for (VehicleTracker tracker : finalFleet.values()) {
            if (tracker.lastKnownZone() instanceof ZoneId zoneId) {
                if (tracker.state() == VehicleState.LOW_BATTERY) {
                    pendingByBucket.computeIfAbsent(
                            new BucketKey(zoneId, tracker.vehicleType()), ignored -> new PendingCounts())
                            .lowBattery++;
                } else if (tracker.state() == VehicleState.WITHDRAWN
                        || tracker.state() == VehicleState.CHARGING
                        || tracker.state() == VehicleState.REPAIRING
                        || tracker.state() == VehicleState.READY_FOR_SERVICE) {
                    pendingByBucket.computeIfAbsent(
                            new BucketKey(zoneId, tracker.vehicleType()), ignored -> new PendingCounts())
                            .withdrawn++;
                }
            }
        }

        Map<PeriodKey, Map<BucketKey, Accumulator>> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey pk) -> pk.periodType().name()).thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents) {
            Map<String, Object> payload = event.payload();
            switch (event.eventType()) {
                case "VehicleBatteryLow" -> {
                    BucketKey bk = new BucketKey(
                            PayloadReader.zoneId(payload, "zoneId"),
                            PayloadReader.vehicleType(payload, "vehicleType"));
                    for (PeriodType pt : PeriodType.values()) {
                        accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), bk)
                                .lowBatteryAlerts++;
                    }
                }
                case "VehicleWithdrawnForMaintenance" -> {
                    BucketKey bk = new BucketKey(
                            PayloadReader.zoneId(payload, "zoneId"),
                            PayloadReader.vehicleType(payload, "vehicleType"));
                    MaintenanceReason reason = PayloadReader.maintenanceReason(payload, "reason");
                    for (PeriodType pt : PeriodType.values()) {
                        Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), bk);
                        switch (reason) {
                            case LOW_BATTERY -> acc.reasonLowBattery++;
                            case BREAKDOWN -> acc.reasonBreakdown++;
                            case EXCESS_USAGE -> acc.reasonExcessUsage++;
                            case INSPECTION -> acc.reasonInspection++;
                            case VANDALISM -> acc.reasonVandalism++;
                        }
                    }
                }
                case "VehicleReturnedToService" -> {
                    BucketKey bk = new BucketKey(
                            PayloadReader.zoneId(payload, "zoneId"),
                            PayloadReader.vehicleType(payload, "vehicleType"));
                    List<MaintenanceWork> works = PayloadReader.maintenanceWorkList(payload, "workPerformed");
                    long outSeconds = Math.max(0L, PayloadReader.requiredLong(payload, "outOfServiceSeconds"));
                    for (PeriodType pt : PeriodType.values()) {
                        Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), bk);
                        acc.completedOrders++;
                        acc.totalOutOfServiceSeconds += outSeconds;
                        for (MaintenanceWork work : works) {
                            switch (work) {
                                case RECHARGE -> acc.workRecharge++;
                                case REPAIR -> acc.workRepair++;
                                case INSPECTION -> acc.workInspection++;
                            }
                        }
                    }
                }
                default -> {
                    // VehicleRetired actualiza la instantánea finalFleet sin distorsionar completedOrders ni MTTR.
                }
            }
        }

        if (!pendingByBucket.isEmpty()) {
            Map<BucketKey, Accumulator> allMap = byPeriod.computeIfAbsent(PeriodKey.all(), ignored -> new TreeMap<>());
            for (BucketKey bk : pendingByBucket.keySet()) {
                allMap.computeIfAbsent(bk, ignored -> new Accumulator());
            }
        }

        List<MaintenanceMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, Map<BucketKey, Accumulator>> entry : byPeriod.entrySet()) {
            List<MaintenanceMetrics> items = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<BucketKey, Accumulator> bucketEntry : entry.getValue().entrySet()) {
                BucketKey bk = bucketEntry.getKey();
                Accumulator acc = bucketEntry.getValue();
                PendingCounts pending = pendingByBucket.get(bk);
                int lowPending = pending == null ? 0 : pending.lowBattery;
                int withdrawnPending = pending == null ? 0 : pending.withdrawn;
                double mttrSeconds = acc.completedOrders == 0
                        ? 0.0
                        : (double) acc.totalOutOfServiceSeconds / acc.completedOrders;
                double mttrHours = mttrSeconds / 3600.0;

                items.add(new MaintenanceMetrics(
                        bk.zoneId(),
                        bk.vehicleType(),
                        acc.lowBatteryAlerts,
                        lowPending,
                        withdrawnPending,
                        new WithdrawalsByReason(
                                acc.reasonLowBattery,
                                acc.reasonBreakdown,
                                acc.reasonExcessUsage,
                                acc.reasonInspection,
                                acc.reasonVandalism),
                        acc.completedOrders,
                        new CompletedByWork(acc.workRecharge, acc.workRepair, acc.workInspection),
                        acc.totalOutOfServiceSeconds,
                        mttrSeconds,
                        mttrHours));
            }
            marts.add(new MaintenanceMart(entry.getKey(), generatedAt, items));
        }
        return marts;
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
