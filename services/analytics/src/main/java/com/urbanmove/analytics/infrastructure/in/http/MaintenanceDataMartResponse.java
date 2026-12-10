package com.urbanmove.analytics.infrastructure.in.http;

import com.fasterxml.jackson.annotation.JsonProperty;

import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;

import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/maintenance` conforme a `dm_maintenance.yaml`. */
public record MaintenanceDataMartResponse(
        String mart,
        String periodType,
        String period,
        String generatedAt,
        List<MaintenanceItemDto> items) {

    public static MaintenanceDataMartResponse from(MaintenanceView view) {
        return new MaintenanceDataMartResponse(
                "dm_maintenance",
                view.periodType().name(),
                view.period().value(),
                view.generatedAt().toString(),
                view.items().stream().map(MaintenanceItemDto::from).toList());
    }

    public record WithdrawalsByReasonDto(
            @JsonProperty("LOW_BATTERY") int lowBattery,
            @JsonProperty("BREAKDOWN") int breakdown,
            @JsonProperty("EXCESS_USAGE") int excessUsage,
            @JsonProperty("INSPECTION") int inspection,
            @JsonProperty("VANDALISM") int vandalism) {
    }

    public record CompletedByWorkDto(
            @JsonProperty("RECHARGE") int recharge,
            @JsonProperty("REPAIR") int repair,
            @JsonProperty("INSPECTION") int inspection) {
    }

    public record MaintenanceItemDto(
            String zoneId,
            String vehicleType,
            int lowBatteryAlertsCount,
            int lowBatteryPendingCount,
            int withdrawnPendingCount,
            WithdrawalsByReasonDto withdrawalsByReason,
            int completedOrdersCount,
            CompletedByWorkDto completedByWork,
            long totalOutOfServiceSeconds,
            double mttrSeconds,
            double mttrHours) {

        static MaintenanceItemDto from(MaintenanceMetrics m) {
            return new MaintenanceItemDto(
                    m.zoneId().value(),
                    m.vehicleType().name(),
                    m.lowBatteryAlertsCount(),
                    m.lowBatteryPendingCount(),
                    m.withdrawnPendingCount(),
                    new WithdrawalsByReasonDto(
                            m.withdrawalsByReason().lowBattery(),
                            m.withdrawalsByReason().breakdown(),
                            m.withdrawalsByReason().excessUsage(),
                            m.withdrawalsByReason().inspection(),
                            m.withdrawalsByReason().vandalism()),
                    m.completedOrdersCount(),
                    new CompletedByWorkDto(
                            m.completedByWork().recharge(),
                            m.completedByWork().repair(),
                            m.completedByWork().inspection()),
                    m.totalOutOfServiceSeconds(),
                    m.mttrSeconds(),
                    m.mttrHours());
        }
    }
}
