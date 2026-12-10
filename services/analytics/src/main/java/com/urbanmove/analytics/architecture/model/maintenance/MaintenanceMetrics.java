package com.urbanmove.analytics.architecture.model.maintenance;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;

/** Métricas de mantenimiento y MTTR por zona y tipo de vehículo (`dm_maintenance`). */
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
}
