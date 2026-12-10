package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Modelo del Data Mart dm_operations (órdenes de recolocación creadas vs completadas y demora). */
public record OperationsMart(
        PeriodKey periodKey,
        Instant generatedAt,
        List<OperationsMetrics> items) {

    public OperationsMart {
        if (periodKey == null) {
            throw new IllegalArgumentException("periodKey must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public record OperationsMetrics(
            ZoneId sourceZoneId,
            ZoneId targetZoneId,
            VehicleType vehicleType,
            RelocationStrategy strategy,
            int ordersCreatedCount,
            int ordersCompletedCount,
            int ordersPendingCount,
            double completionRate,
            int plannedVehiclesCount,
            int movedVehiclesCount,
            long totalExecutionSeconds,
            double avgExecutionSeconds,
            long totalDelaySeconds,
            double avgDelaySeconds,
            int onTimeOrdersCount,
            double onTimeRate) {

        public OperationsMetrics {
            if (sourceZoneId == null || targetZoneId == null) {
                throw new IllegalArgumentException("sourceZoneId and targetZoneId must not be null");
            }

            if (vehicleType == null) {
                throw new IllegalArgumentException("vehicleType must not be null");
            }

            if (strategy == null) {
                throw new IllegalArgumentException("strategy must not be null");
            }

            if (ordersCreatedCount < 0 || ordersCompletedCount < 0 || ordersPendingCount < 0
                    || plannedVehiclesCount < 0 || movedVehiclesCount < 0
                    || totalExecutionSeconds < 0 || avgExecutionSeconds < 0
                    || totalDelaySeconds < 0 || avgDelaySeconds < 0 || onTimeOrdersCount < 0) {
                throw new IllegalArgumentException("operation counts and durations must be >= 0");
            }
			
            if (completionRate < 0 || completionRate > 1 || onTimeRate < 0 || onTimeRate > 1) {
                throw new IllegalArgumentException("rates must be in [0, 1]");
            }
        }
    }
}
