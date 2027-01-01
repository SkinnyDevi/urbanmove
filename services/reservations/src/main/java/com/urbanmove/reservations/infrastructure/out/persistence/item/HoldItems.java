package com.urbanmove.reservations.infrastructure.out.persistence.item;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.HOLD_EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.timestamp;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredString;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.time.Instant;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción de los candados de vehículo y de usuario; nunca escribe `expiresAt`, que es el TTL de DynamoDB. */
public final class HoldItems {

    private HoldItems() {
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
}
