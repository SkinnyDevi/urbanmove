package com.urbanmove.reservations.infrastructure.in.http;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** DTO JSON de salida de una reserva alineado con el esquema `Reservation` de `reservations.yaml`. */
public record ReservationResponse(
        String reservationId,
        String vehicleId,
        String vehicleType,
        String userId,
        String zoneId,
        String status,
        String reservedAt,
        String expiresAt,
        String cancelledAt,
        String cancellationReason,
        String expiredAt,
        String convertedAt,
        String rideId) {

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    public static String formatInstant(Instant instant) {
        return FIXED_UTC.format(instant);
    }

    public static String statusOf(Reservation reservation) {
        return switch (reservation) {
            case ActiveReservation _ -> "ACTIVE";
            case CancelledReservation _ -> "CANCELLED";
            case ExpiredReservation _ -> "EXPIRED";
            case ConvertedReservation _ -> "CONVERTED";
        };
    }

    public static ReservationResponse from(Reservation reservation) {
        String cancelledAt = null;
        String cancellationReason = null;
        String expiredAt = null;
        String convertedAt = null;
        String rideId = null;
        switch (reservation) {
            case ActiveReservation _ -> {
                // Campos de cierre nulos mientras la reserva está ACTIVE.
            }
            case CancelledReservation cancelled -> {
                cancelledAt = formatInstant(cancelled.cancelledAt());
                cancellationReason = cancelled.cancellationReason()
                        .map(CancellationReason::value)
                        .orElse(null);
            }
            case ExpiredReservation expired -> expiredAt = formatInstant(expired.expiredAt());
            case ConvertedReservation converted -> {
                convertedAt = formatInstant(converted.convertedAt());
                rideId = converted.rideId().value();
            }
        }
        return new ReservationResponse(
                reservation.reservationId().value(),
                reservation.vehicleId().value(),
                reservation.vehicleType().name(),
                reservation.userId().value(),
                reservation.zoneId().value(),
                statusOf(reservation),
                formatInstant(reservation.reservedAt()),
                formatInstant(reservation.expiresAt()),
                cancelledAt,
                cancellationReason,
                expiredAt,
                convertedAt,
                rideId);
    }

    /** DTO JSON de salida paginada alineado con `ListReservations.Page` de `reservations.yaml`. */
    public record PageResponse(String nextCursor, List<ReservationResponse> items) {

        public static PageResponse from(ListReservations.Page page) {
            return new PageResponse(
                    page.nextCursor().orElse(null),
                    page.items().stream().map(ReservationResponse::from).toList());
        }
    }
}
