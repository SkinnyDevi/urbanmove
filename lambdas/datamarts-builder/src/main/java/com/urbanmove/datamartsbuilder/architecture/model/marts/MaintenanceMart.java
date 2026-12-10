package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Modelo del Data Mart dm_maintenance (pendientes de recarga/reparación y MTTR). */
public record MaintenanceMart(
        PeriodKey periodKey,
        Instant generatedAt,
        List<MaintenanceMetrics> items) {

    public MaintenanceMart {
        if (periodKey == null) {
            throw new IllegalArgumentException("periodKey must not be null");
        }
        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }
        items = items == null ? List.of() : List.copyOf(items);
    }

    public record WithdrawalsByReason(
            int lowBattery,
            int breakdown,
            int excessUsage,
            int inspection,
            int vandalism) {

        public static final WithdrawalsByReason ZERO = new WithdrawalsByReason(0, 0, 0, 0, 0);

        public WithdrawalsByReason {
            if (lowBattery < 0 || breakdown < 0 || excessUsage < 0 || inspection < 0 || vandalism < 0) {
                throw new IllegalArgumentException("withdrawal counts must be >= 0");
            }
        }
    }

    public record CompletedByWork(
            int recharge,
            int repair,
            int inspection) {

        public static final CompletedByWork ZERO = new CompletedByWork(0, 0, 0);

        public CompletedByWork {
            if (recharge < 0 || repair < 0 || inspection < 0) {
                throw new IllegalArgumentException("completed work counts must be >= 0");
            }
        }
    }

    public record MaintenanceMetrics(
            ZoneId zoneId,
            VehicleType vehicleType,
            int lowBatteryAlertsCount,
            int lowBatteryPendingCount,
            int withdrawnPendingCount,
            WithdrawalsByReason withdrawalsByReason,
            int completedOrdersCount,
            CompletedByWork completedByWork,
            long totalOutOfServiceSeconds,
            double mttrSeconds,
            double mttrHours) {

        public MaintenanceMetrics {
            if (zoneId == null) {
                throw new IllegalArgumentException("zoneId must not be null");
            }

            if (vehicleType == null) {
                throw new IllegalArgumentException("vehicleType must not be null");
            }

            if (lowBatteryAlertsCount < 0 || lowBatteryPendingCount < 0 || withdrawnPendingCount < 0
                    || completedOrdersCount < 0 || totalOutOfServiceSeconds < 0
                    || mttrSeconds < 0 || mttrHours < 0) {
                throw new IllegalArgumentException("maintenance metrics must be >= 0");
            }

            if (withdrawalsByReason == null) {
                throw new IllegalArgumentException("withdrawalsByReason must not be null");
            }
			
            if (completedByWork == null) {
                throw new IllegalArgumentException("completedByWork must not be null");
            }
        }
    }
}
