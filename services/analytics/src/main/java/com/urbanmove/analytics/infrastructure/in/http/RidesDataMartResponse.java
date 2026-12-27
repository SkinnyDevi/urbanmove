package com.urbanmove.analytics.infrastructure.in.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.rides.RidesView;
import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/rides` conforme a `dm_rides.yaml`. */
public record RidesDataMartResponse(
        String mart,
        String periodType,
        String period,
        String generatedAt,
        List<RideItemDto> items) {

    public static RidesDataMartResponse from(RidesView view) {
        return new RidesDataMartResponse(
                "dm_rides",
                view.periodType().name(),
                view.period().value(),
                view.generatedAt().toString(),
                view.items().stream().map(RideItemDto::from).toList());
    }

    public record RideItemDto(
            String originZoneId,
            String destinationZoneId,
            String vehicleType,
            String timeSlotLabel,
            int ridesCount,
            long totalDurationSeconds,
            double avgDurationSeconds,
            double avgDurationMinutes,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double totalDistanceKm,
            Double avgDistanceKm,
            double totalRevenueEur,
            double avgCostEur) {

        static RideItemDto from(RideMetrics m) {
            return new RideItemDto(
                    m.originZoneId().value(),
                    m.destinationZoneId().value(),
                    m.vehicleType().name(),
                    m.timeSlotLabel().value(),
                    m.ridesCount(),
                    m.totalDurationSeconds(),
                    m.avgDurationSeconds(),
                    m.avgDurationMinutes(),
                    m.totalDistanceKm(),
                    m.avgDistanceKm(),
                    m.totalRevenueEur(),
                    m.avgCostEur());
        }
    }
}
