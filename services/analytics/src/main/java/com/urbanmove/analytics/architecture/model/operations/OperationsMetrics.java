package com.urbanmove.analytics.architecture.model.operations;

import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;

/** Métricas operacionales de recolocación por ruta, tipo y estrategia (`dm_operations`). */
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
}
