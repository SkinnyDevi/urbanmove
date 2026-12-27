package com.urbanmove.analytics.architecture.model.rides;

import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;

/** Métricas de viajes por par origen-destino, franja y tipo (`dm_rides`). */
public record RideMetrics(
        ZoneId originZoneId,
        ZoneId destinationZoneId,
        VehicleType vehicleType,
        TimeSlotLabel timeSlotLabel,
        int ridesCount,
        long totalDurationSeconds,
        double avgDurationSeconds,
        double avgDurationMinutes,
        Double totalDistanceKm,
        Double avgDistanceKm,
        double totalRevenueEur,
        double avgCostEur) {
}
