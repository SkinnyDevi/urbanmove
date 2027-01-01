package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.HOLD_EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.timestamp;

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
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción entre ítems DynamoDB y tipos del dominio (nunca escribe `expiresAt` en RESERVATION# ni HOLD). */
public final class ReservationItems {

    private ReservationItems() {
    }

    static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    public static Map<String, AttributeValue> toItem(Reservation reservation) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(PK, s(ReservationsTable.reservationKey(reservation.reservationId().value())));
        item.put("entityType", s("RESERVATION"));
        item.put("reservationId", s(reservation.reservationId().value()));
        item.put("vehicleId", s(reservation.vehicleId().value()));
        item.put("vehicleType", s(reservation.vehicleType().name()));
        item.put("userId", s(reservation.userId().value()));
        item.put("zoneId", s(reservation.zoneId().value()));
        item.put("reservedAt", s(timestamp(reservation.reservedAt())));
        item.put(HOLD_EXPIRES_AT, s(timestamp(reservation.expiresAt())));
        item.put("originCorrelationId", s(reservation.originCorrelationId().toString()));
        item.put("version", n(reservation.version()));
        item.put(GSI2_PK, s(ReservationsTable.userPartition(reservation.userId().value())));
        item.put(
                GSI2_SK,
                s(ReservationsTable.userReservationSortKey(
                        reservation.reservedAt(), reservation.reservationId().value())));
        item.put(GSI3_PK, s(ReservationsTable.dailyReservationsPartition(reservation.reservedAt())));
        item.put(
                GSI3_SK,
                s(ReservationsTable.dailyReservationSortKey(
                        reservation.reservedAt(), reservation.reservationId().value())));

        switch (reservation) {
            case ActiveReservation active -> {
                item.put("status", s("ACTIVE"));
                item.put(GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION));
                item.put(
                        GSI1_SK,
                        s(ReservationsTable.activeExpirationSortKey(
                                active.expiresAt(), active.reservationId().value())));
            }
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

    public static Reservation fromItem(Map<String, AttributeValue> item) {
        ReservationId reservationId = new ReservationId(requiredString(item, "reservationId"));
        VehicleId vehicleId = new VehicleId(requiredString(item, "vehicleId"));
        VehicleType vehicleType = VehicleType.valueOf(requiredString(item, "vehicleType"));
        UserId userId = new UserId(requiredString(item, "userId"));
        ZoneId zoneId = new ZoneId(requiredString(item, "zoneId"));
        Instant reservedAt = Instant.parse(requiredString(item, "reservedAt"));
        Instant holdExpiresAt = Instant.parse(requiredString(item, HOLD_EXPIRES_AT));
        UUID originCorrelationId = UUID.fromString(requiredString(item, "originCorrelationId"));
        long version = requiredLong(item, "version");
        String status = requiredString(item, "status");

        return switch (status) {
            case "ACTIVE" -> new ActiveReservation(
                    new ReservationDetails(
                            reservationId, vehicleId, vehicleType, userId, zoneId,
                            new ReservationWindow(reservedAt, holdExpiresAt), originCorrelationId),
                    version);
            case "CANCELLED" -> {
                Instant cancelledAt = Instant.parse(requiredString(item, "cancelledAt"));
                Optional<CancellationReason> reason = optionalString(item, "cancellationReason")
                        .map(CancellationReason::new);
                yield new CancelledReservation(
                        new ReservationDetails(
                                reservationId, vehicleId, vehicleType, userId, zoneId,
                                new ReservationWindow(reservedAt, holdExpiresAt), originCorrelationId),
                        version, cancelledAt, reason);
            }
            case "EXPIRED" -> new ExpiredReservation(
                    new ReservationDetails(
                            reservationId, vehicleId, vehicleType, userId, zoneId,
                            new ReservationWindow(reservedAt, holdExpiresAt), originCorrelationId),
                    version, Instant.parse(requiredString(item, "expiredAt")));
            case "CONVERTED" -> new ConvertedReservation(
                    new ReservationDetails(
                            reservationId, vehicleId, vehicleType, userId, zoneId,
                            new ReservationWindow(reservedAt, holdExpiresAt), originCorrelationId),
                    version, Instant.parse(requiredString(item, "convertedAt")), new RideId(requiredString(item, "rideId")));
            default -> throw new IllegalStateException("Unknown reservation status in DynamoDB: " + status);
        };
    }

    public static Map<String, AttributeValue> vehicleHoldItem(ActiveReservation reservation) {
        return Map.of(
                PK, s(ReservationsTable.vehicleHoldKey(reservation.vehicleId().value())),
                "reservationId", s(reservation.reservationId().value()),
                "userId", s(reservation.userId().value()),
                HOLD_EXPIRES_AT, s(timestamp(reservation.expiresAt())));
    }

    public static ActiveHold vehicleHoldFromItem(VehicleId vehicleId, Map<String, AttributeValue> item) {
        return new ActiveHold(
                vehicleId,
                new ReservationId(requiredString(item, "reservationId")),
                new UserId(requiredString(item, "userId")),
                Instant.parse(requiredString(item, HOLD_EXPIRES_AT)));
    }

    public static Map<String, AttributeValue> userHoldItem(ActiveReservation reservation) {
        return Map.of(
                PK, s(ReservationsTable.userHoldKey(reservation.userId().value())),
                "reservationId", s(reservation.reservationId().value()),
                "vehicleId", s(reservation.vehicleId().value()),
                HOLD_EXPIRES_AT, s(timestamp(reservation.expiresAt())));
    }

    public static ReservationReader.UserHold userHoldFromItem(UserId userId, Map<String, AttributeValue> item) {
        return new ReservationReader.UserHold(
                userId,
                new ReservationId(requiredString(item, "reservationId")),
                new VehicleId(requiredString(item, "vehicleId")),
                Instant.parse(requiredString(item, HOLD_EXPIRES_AT)));
    }

    public static Map<String, AttributeValue> activeRideItem(RideStartedPlan.ActiveRideWrite write) {
        return Map.of(
                PK, s(ReservationsTable.vehicleRideKey(write.vehicleId().value())),
                "rideId", s(write.rideId().value()),
                "userId", s(write.userId().value()),
                "startedAt", s(timestamp(write.startedAt())),
                EXPIRES_AT, n(write.markerExpiresAt().getEpochSecond()));
    }

    public static ReservationReader.ActiveRideMarker activeRideFromItem(
            VehicleId vehicleId, Map<String, AttributeValue> item) {
        return new ReservationReader.ActiveRideMarker(
                vehicleId,
                new RideId(requiredString(item, "rideId")),
                new UserId(requiredString(item, "userId")),
                Instant.parse(requiredString(item, "startedAt")),
                Instant.ofEpochSecond(requiredLong(item, EXPIRES_AT)));
    }

    public static Map<String, AttributeValue> rideEndedItem(
            RideId rideId, VehicleId vehicleId, Instant finishedAt, Instant ttlExpiresAt) {
        return Map.of(
                PK, s(ReservationsTable.rideEndedKey(rideId.value())),
                "rideId", s(rideId.value()),
                "vehicleId", s(vehicleId.value()),
                "finishedAt", s(timestamp(finishedAt)),
                EXPIRES_AT, n(ttlExpiresAt.getEpochSecond()));
    }

    public static ReservationReader.EndedRideTombstone rideEndedFromItem(
            RideId rideId, Map<String, AttributeValue> item) {
        return new ReservationReader.EndedRideTombstone(
                rideId,
                new VehicleId(requiredString(item, "vehicleId")),
                Instant.parse(requiredString(item, "finishedAt")));
    }

    public static Map<String, AttributeValue> processedEventItem(
            UUID eventId, String eventType, Instant processedAt) {
        return Map.of(
                PK, s(ReservationsTable.processedKey(eventId.toString())),
                "eventId", s(eventId.toString()),
                "eventType", s(eventType),
                "processedAt", s(timestamp(processedAt)));
    }

    static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + name + "' in DynamoDB item");
        }
        return value.s();
    }

    static Optional<String> optionalString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null || value.s().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value.s());
    }

    static long requiredLong(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) {
            throw new IllegalStateException("Missing numeric attribute '" + name + "' in DynamoDB item");
        }
        return Long.parseLong(value.n());
    }
}
