package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Modelo del Data Mart dm_rides (matriz origen-destino, duración media y coste medio por franja). */
public record RidesMart(
        PeriodKey periodKey,
        Instant generatedAt,
        List<RideMetrics> items) {

    public RidesMart {
        if (periodKey == null) {
            throw new IllegalArgumentException("periodKey must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public record RideMetrics(
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            VehicleType vehicleType,
            String timeSlotLabel,
            int ridesCount,
            long totalDurationSeconds,
            double avgDurationSeconds,
            double avgDurationMinutes,
            Double totalDistanceKm,
            Double avgDistanceKm,
            double totalRevenueEur,
            double avgCostEur) {

        public RideMetrics {
            if (originZoneId == null || destinationZoneId == null) {
                throw new IllegalArgumentException("originZoneId and destinationZoneId must not be null");
            }

            if (vehicleType == null) {
                throw new IllegalArgumentException("vehicleType must not be null");
            }

            if (timeSlotLabel == null || timeSlotLabel.isBlank()) {
                throw new IllegalArgumentException("timeSlotLabel must not be blank");
            }

            if (ridesCount < 0 || totalDurationSeconds < 0 || avgDurationSeconds < 0
                    || avgDurationMinutes < 0 || totalRevenueEur < 0 || avgCostEur < 0) {
                throw new IllegalArgumentException("ride metrics must be >= 0");
            }
			
            if ((totalDistanceKm != null && totalDistanceKm < 0)
                    || (avgDistanceKm != null && avgDistanceKm < 0)) {
                throw new IllegalArgumentException("distance metrics must be >= 0");
            }
        }
    }
}
