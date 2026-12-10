package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;

import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/fleet` conforme a `dm_fleet.yaml`. */
public record FleetDataMartResponse(
        String mart,
        String snapshotAt,
        String generatedAt,
        List<FleetItemDto> items) {

    public static FleetDataMartResponse from(FleetView view) {
        return new FleetDataMartResponse(
                "dm_fleet",
                view.snapshotAt().toString(),
                view.generatedAt().toString(),
                view.items().stream().map(FleetItemDto::from).toList());
    }

    public record FleetItemDto(
            String zoneId,
            String vehicleType,
            int availableCount,
            int reservedCount,
            int inUseCount,
            int lowBatteryCount,
            int withdrawnCount,
            int chargingCount,
            int repairingCount,
            int readyForServiceCount,
            int retiredCount,
            int totalCount,
            int activeFleetCount) {

        static FleetItemDto from(FleetStateBreakdown b) {
            return new FleetItemDto(
                    b.zoneRef().asNullableValue(),
                    b.vehicleType().name(),
                    b.availableCount(),
                    b.reservedCount(),
                    b.inUseCount(),
                    b.lowBatteryCount(),
                    b.withdrawnCount(),
                    b.chargingCount(),
                    b.repairingCount(),
                    b.readyForServiceCount(),
                    b.retiredCount(),
                    b.totalCount(),
                    b.activeFleetCount());
        }
    }
}
