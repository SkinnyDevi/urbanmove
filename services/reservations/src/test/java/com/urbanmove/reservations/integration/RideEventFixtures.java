package com.urbanmove.reservations.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Constructores puros de fixtures JSON de eventos `RideStarted` y `RideFinished` (sin arranque de Docker). */
public final class RideEventFixtures {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RideEventFixtures() {
    }

    public static String rideStartedJson(
            UUID eventId,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String reservationId,
            String originZoneId,
            Instant startedAt,
            UUID correlationId) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rideId", rideId);
            payload.put("vehicleId", vehicleId);
            payload.put("vehicleType", vehicleType);
            payload.put("userId", userId);
            payload.put("reservationId", reservationId);
            payload.put("originZoneId", originZoneId);
            payload.put("startedAt", ReservationsTable.timestamp(startedAt));

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId.toString());
            envelope.put("timestamp", ReservationsTable.timestamp(startedAt));
            envelope.put("source", "urbanmove.rides");
            envelope.put("eventType", "RideStarted");
            envelope.put("schemaVersion", "1.0.0");
            envelope.put("correlationId", correlationId.toString());
            envelope.put("payload", payload);
            return JSON.writeValueAsString(envelope);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String rideFinishedJson(
            UUID eventId,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String originZoneId,
            String destinationZoneId,
            Instant startedAt,
            Instant finishedAt,
            UUID correlationId) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rideId", rideId);
            payload.put("vehicleId", vehicleId);
            payload.put("vehicleType", vehicleType);
            payload.put("userId", userId);
            payload.put("originZoneId", originZoneId);
            payload.put("destinationZoneId", destinationZoneId);
            payload.put("startedAt", ReservationsTable.timestamp(startedAt));
            payload.put("finishedAt", ReservationsTable.timestamp(finishedAt));
            payload.put("durationSeconds", Math.max(0, finishedAt.getEpochSecond() - startedAt.getEpochSecond()));
            payload.put("preliminaryCost", Map.of("amount", 1.80, "currency", "EUR"));

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId.toString());
            envelope.put("timestamp", ReservationsTable.timestamp(finishedAt));
            envelope.put("source", "urbanmove.rides");
            envelope.put("eventType", "RideFinished");
            envelope.put("schemaVersion", "1.0.0");
            envelope.put("correlationId", correlationId.toString());
            envelope.put("payload", payload);
            return JSON.writeValueAsString(envelope);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
