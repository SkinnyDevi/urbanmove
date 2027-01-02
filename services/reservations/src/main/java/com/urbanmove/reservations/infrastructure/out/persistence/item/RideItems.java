package com.urbanmove.reservations.infrastructure.out.persistence.item;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.timestamp;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredLong;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredString;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción de lo que dejan los eventos de viaje: marcador activo, lápida de viaje terminado y evento procesado. */
public final class RideItems {

    private RideItems() {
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
}
