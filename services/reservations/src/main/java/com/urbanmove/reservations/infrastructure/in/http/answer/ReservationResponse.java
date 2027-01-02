package com.urbanmove.reservations.infrastructure.in.http.answer;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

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
        Closing closing = closingOf(reservation);
        return new ReservationResponse(
                reservation.reservationId().value(),
                reservation.vehicleId().value(),
                reservation.vehicleType().name(),
                reservation.userId().value(),
                reservation.zoneId().value(),
                statusOf(reservation),
                formatInstant(reservation.reservedAt()),
                formatInstant(reservation.expiresAt()),
                closing.cancelledAt(),
                closing.cancellationReason(),
                closing.expiredAt(),
                closing.convertedAt(),
                closing.rideId());
    }

    private static Closing closingOf(Reservation reservation) {
        return switch (reservation) {
            case ActiveReservation _ -> new Closing(null, null, null, null, null);
            case CancelledReservation cancelled -> new Closing(
                    formatInstant(cancelled.cancelledAt()),
                    cancelled.cancellationReason().map(CancellationReason::value).orElse(null),
                    null,
                    null,
                    null);
            case ExpiredReservation expired ->
                    new Closing(null, null, formatInstant(expired.expiredAt()), null, null);
            case ConvertedReservation converted -> new Closing(
                    null, null, null, formatInstant(converted.convertedAt()), converted.rideId().value());
        };
    }

    /** Campos de cierre; todos nulos mientras la reserva está ACTIVE. */
    private record Closing(
            String cancelledAt, String cancellationReason, String expiredAt, String convertedAt, String rideId) {}
}
