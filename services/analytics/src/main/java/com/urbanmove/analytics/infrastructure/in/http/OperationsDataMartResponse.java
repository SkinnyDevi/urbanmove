package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;

import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/operations` conforme a `dm_operations.yaml`. */
public record OperationsDataMartResponse(
        String mart,
        String periodType,
        String period,
        String generatedAt,
        List<OperationsItemDto> items) {

    public static OperationsDataMartResponse from(OperationsView view) {
        return new OperationsDataMartResponse(
                "dm_operations",
                view.periodType().name(),
                view.period().value(),
                view.generatedAt().toString(),
                view.items().stream().map(OperationsItemDto::from).toList());
    }

    public record OperationsItemDto(
            String sourceZoneId,
            String targetZoneId,
            String vehicleType,
            String strategy,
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

        static OperationsItemDto from(OperationsMetrics m) {
            return new OperationsItemDto(
                    m.sourceZoneId().value(),
                    m.targetZoneId().value(),
                    m.vehicleType().name(),
                    m.strategy().name(),
                    m.ordersCreatedCount(),
                    m.ordersCompletedCount(),
                    m.ordersPendingCount(),
                    m.completionRate(),
                    m.plannedVehiclesCount(),
                    m.movedVehiclesCount(),
                    m.totalExecutionSeconds(),
                    m.avgExecutionSeconds(),
                    m.totalDelaySeconds(),
                    m.avgDelaySeconds(),
                    m.onTimeOrdersCount(),
                    m.onTimeRate());
        }
    }
}
