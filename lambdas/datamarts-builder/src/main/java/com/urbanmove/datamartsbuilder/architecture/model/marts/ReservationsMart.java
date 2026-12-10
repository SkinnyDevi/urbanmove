package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Modelo del Data Mart dm_reservations (tasa de expiración, cancelación y conversión por zona). */
public record ReservationsMart(
        PeriodKey periodKey,
        Instant generatedAt,
        List<ReservationMetrics> items) {

    public ReservationsMart {
        if (periodKey == null) {
            throw new IllegalArgumentException("periodKey must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public record ReservationMetrics(
            ZoneId zoneId,
            VehicleType vehicleType,
            int createdCount,
            int convertedCount,
            int cancelledCount,
            int expiredCount,
            int unusedCount,
            double expirationRate,
            double cancellationRate,
            double unusedRate,
            double conversionRate,
            Double avgReservationLeadSeconds) {

        public ReservationMetrics {
            if (zoneId == null) {
                throw new IllegalArgumentException("zoneId must not be null");
            }

            if (vehicleType == null) {
                throw new IllegalArgumentException("vehicleType must not be null");
            }

            if (createdCount < 0 || convertedCount < 0 || cancelledCount < 0
                    || expiredCount < 0 || unusedCount < 0) {
                throw new IllegalArgumentException("reservation counts must be >= 0");
            }

            if (expirationRate < 0 || expirationRate > 1
                    || cancellationRate < 0 || cancellationRate > 1
                    || unusedRate < 0 || unusedRate > 1
                    || conversionRate < 0 || conversionRate > 1) {
                throw new IllegalArgumentException("reservation rates must be in [0, 1]");
            }
			
            if (avgReservationLeadSeconds != null && avgReservationLeadSeconds < 0) {
                throw new IllegalArgumentException("avgReservationLeadSeconds must be >= 0");
            }
        }
    }
}
