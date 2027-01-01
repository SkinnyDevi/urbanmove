package com.urbanmove.reservations.infrastructure.in.http.answer;

import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import java.util.List;

/** DTO JSON de salida paginada alineado con `ListReservations.Page` de `reservations.yaml`. */
public record ReservationPageResponse(String nextCursor, List<ReservationResponse> items) {

    public static ReservationPageResponse from(ListReservations.Page page) {
        return new ReservationPageResponse(
                page.nextCursor().orElse(null),
                page.items().stream().map(ReservationResponse::from).toList());
    }
}
