package com.urbanmove.reservations.infrastructure.in.http.answer;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import java.util.List;

/** DTO JSON de salida del barrido de expiración alineado con `ExpirationBatchResult` de `reservations.yaml`. */
public record ExpirationBatchResponse(
        int expiredCount,
        List<String> reservationIds,
        boolean hasMore,
        String processedAt) {

    public static ExpirationBatchResponse from(ExpireReservations.BatchSummary summary) {
        return new ExpirationBatchResponse(
                summary.expiredCount(),
                summary.reservationIds().stream().map(ReservationId::value).toList(),
                summary.hasMore(),
                ReservationResponse.formatInstant(summary.processedAt()));
    }
}
