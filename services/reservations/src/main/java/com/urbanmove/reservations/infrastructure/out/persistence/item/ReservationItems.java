package com.urbanmove.reservations.infrastructure.out.persistence.item;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.HOLD_EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.timestamp;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.optionalString;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredLong;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredString;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción entre el ítem `RESERVATION#` y la reserva; nunca escribe `expiresAt`, que es el TTL de DynamoDB. */
public final class ReservationItems {

    private ReservationItems() {
    }

    public static Map<String, AttributeValue> toItem(Reservation reservation) {
        Map<String, AttributeValue> item = commonAttributes(reservation);
        switch (reservation) {
            case ActiveReservation active -> putActiveAttributes(item, active);
            case CancelledReservation cancelled -> {
                item.put("status", s("CANCELLED"));
                item.put("cancelledAt", s(timestamp(cancelled.cancelledAt())));
                cancelled.cancellationReason().ifPresent(r -> item.put("cancellationReason", s(r.value())));
            }
            case ExpiredReservation expired -> {
                item.put("status", s("EXPIRED"));
                item.put("expiredAt", s(timestamp(expired.expiredAt())));
            }
            case ConvertedReservation converted -> {
                item.put("status", s("CONVERTED"));
                item.put("convertedAt", s(timestamp(converted.convertedAt())));
                item.put("rideId", s(converted.rideId().value()));
            }
        }
        return item;
    }

    private static Map<String, AttributeValue> commonAttributes(Reservation reservation) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        String reservationId = reservation.reservationId().value();
        Instant reservedAt = reservation.reservedAt();
        item.put(PK, s(ReservationsTable.reservationKey(reservationId)));
        item.put("entityType", s("RESERVATION"));
        item.put("reservationId", s(reservationId));
        item.put("vehicleId", s(reservation.vehicleId().value()));
        item.put("vehicleType", s(reservation.vehicleType().name()));
        item.put("userId", s(reservation.userId().value()));
        item.put("zoneId", s(reservation.zoneId().value()));
        item.put("reservedAt", s(timestamp(reservedAt)));
        item.put(HOLD_EXPIRES_AT, s(timestamp(reservation.expiresAt())));
        item.put("originCorrelationId", s(reservation.originCorrelationId().toString()));
        item.put("version", n(reservation.version()));
        item.put(GSI2_PK, s(ReservationsTable.userPartition(reservation.userId().value())));
        item.put(GSI2_SK, s(ReservationsTable.userReservationSortKey(reservedAt, reservationId)));
        item.put(GSI3_PK, s(ReservationsTable.dailyReservationsPartition(reservedAt)));
        item.put(GSI3_SK, s(ReservationsTable.dailyReservationSortKey(reservedAt, reservationId)));
        return item;
    }

    /** `gsi1` es disperso: solo lo llevan las reservas activas. */
    private static void putActiveAttributes(Map<String, AttributeValue> item, ActiveReservation active) {
        String expirationSortKey =
                ReservationsTable.activeExpirationSortKey(active.expiresAt(), active.reservationId().value());
        item.put("status", s("ACTIVE"));
        item.put(GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION));
        item.put(GSI1_SK, s(expirationSortKey));
    }

    public static Reservation fromItem(Map<String, AttributeValue> item) {
        ReservationDetails details = detailsFrom(item);
        long version = requiredLong(item, "version");
        String status = requiredString(item, "status");

        return switch (status) {
            case "ACTIVE" -> new ActiveReservation(details, version);
            case "CANCELLED" -> new CancelledReservation(
                    details,
                    version,
                    Instant.parse(requiredString(item, "cancelledAt")),
                    optionalString(item, "cancellationReason").map(CancellationReason::new));
            case "EXPIRED" -> new ExpiredReservation(
                    details, version, Instant.parse(requiredString(item, "expiredAt")));
            case "CONVERTED" -> new ConvertedReservation(
                    details,
                    version,
                    Instant.parse(requiredString(item, "convertedAt")),
                    new RideId(requiredString(item, "rideId")));
            default -> throw new IllegalStateException("Unknown reservation status in DynamoDB: " + status);
        };
    }

    private static ReservationDetails detailsFrom(Map<String, AttributeValue> item) {
        return new ReservationDetails(
                new ReservationId(requiredString(item, "reservationId")),
                new VehicleId(requiredString(item, "vehicleId")),
                VehicleType.valueOf(requiredString(item, "vehicleType")),
                new UserId(requiredString(item, "userId")),
                new ZoneId(requiredString(item, "zoneId")),
                new ReservationWindow(
                        Instant.parse(requiredString(item, "reservedAt")),
                        Instant.parse(requiredString(item, HOLD_EXPIRES_AT))),
                UUID.fromString(requiredString(item, "originCorrelationId")));
    }
}
