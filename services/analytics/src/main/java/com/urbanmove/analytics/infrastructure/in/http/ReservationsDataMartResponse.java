package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;
import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/reservations` conforme a `dm_reservations.yaml`. */
public record ReservationsDataMartResponse(
        String mart,
        String periodType,
        String period,
        String generatedAt,
        List<ReservationItemDto> items) {

    public static ReservationsDataMartResponse from(ReservationsView view) {
        return new ReservationsDataMartResponse(
                "dm_reservations",
                view.periodType().name(),
                view.period().value(),
                view.generatedAt().toString(),
                view.items().stream().map(ReservationItemDto::from).toList());
    }

    public record ReservationItemDto(
            String zoneId,
            String vehicleType,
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

        static ReservationItemDto from(ReservationMetrics m) {
            return new ReservationItemDto(
                    m.zoneId().value(),
                    m.vehicleType().name(),
                    m.createdCount(),
                    m.convertedCount(),
                    m.cancelledCount(),
                    m.expiredCount(),
                    m.unusedCount(),
                    m.expirationRate(),
                    m.cancellationRate(),
                    m.unusedRate(),
                    m.conversionRate(),
                    m.avgReservationLeadSeconds());
        }
    }
}
