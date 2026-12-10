package com.urbanmove.analytics.architecture.model.reservations;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;

/** Métricas de reservas y conversión por zona y tipo de vehículo (`dm_reservations`). */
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
}
