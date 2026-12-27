package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Helpers de fixtures para construir TrustedEvent en tests unitarios puros. */
final class TestEvents {

    private TestEvents() {
    }

    static TrustedEvent event(
            String eventId,
            String timestamp,
            String eventType,
            Map<String, Object> payload) {
        Instant ts = Instant.parse(timestamp);
        return new TrustedEvent(
                new EventEnvelope(eventId, ts, "urbanmove.test", eventType, "1.0.0", "corr-" + eventId),
                ts,
                false,
                payload);
    }

    static TrustedEvent userRegistered(String eventId, String ts, String userId, String role) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("userId", userId);
        payload.put("emailHash", "a".repeat(64));
        payload.put("fullNameHash", "b".repeat(64));
        payload.put("role", role);
        return event(eventId, ts, "UserRegistered", payload);
    }

    static TrustedEvent vehiclePurchased(
            String eventId, String ts, String vehicleId, String vehicleType, String zoneId) {
        return event(eventId, ts, "VehiclePurchased", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "initialZoneId", zoneId));
    }

    static TrustedEvent vehicleReserved(
            String eventId,
            String ts,
            String reservationId,
            String vehicleId,
            String vehicleType,
            String userId,
            String zoneId) {
        return event(eventId, ts, "VehicleReserved", Map.of(
                "reservationId", reservationId,
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "userId", userId,
                "zoneId", zoneId,
                "expiresAt", Instant.parse(ts).plusSeconds(900).toString()));
    }

    static TrustedEvent reservationCancelled(
            String eventId,
            String ts,
            String reservationId,
            String vehicleId,
            String vehicleType,
            String userId,
            String zoneId) {
        return event(eventId, ts, "ReservationCancelled", Map.of(
                "reservationId", reservationId,
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "userId", userId,
                "zoneId", zoneId));
    }

    static TrustedEvent reservationExpired(
            String eventId,
            String ts,
            String reservationId,
            String vehicleId,
            String vehicleType,
            String userId,
            String zoneId) {
        return event(eventId, ts, "ReservationExpired", Map.of(
                "reservationId", reservationId,
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "userId", userId,
                "zoneId", zoneId));
    }

    static TrustedEvent rideStarted(
            String eventId,
            String ts,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String reservationId,
            String originZoneId,
            String startedAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rideId", rideId);
        payload.put("vehicleId", vehicleId);
        payload.put("vehicleType", vehicleType);
        payload.put("userId", userId);
        payload.put("reservationId", reservationId);
        payload.put("originZoneId", originZoneId);
        payload.put("startedAt", startedAt);
        return event(eventId, ts, "RideStarted", payload);
    }

    static TrustedEvent rideFinished(
            String eventId,
            String ts,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String originZoneId,
            String destinationZoneId,
            String startedAt,
            String finishedAt,
            long durationSeconds,
            Double distanceKm,
            double costEur) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rideId", rideId);
        payload.put("vehicleId", vehicleId);
        payload.put("vehicleType", vehicleType);
        payload.put("userId", userId);
        payload.put("originZoneId", originZoneId);
        payload.put("destinationZoneId", destinationZoneId);
        payload.put("startedAt", startedAt);
        payload.put("finishedAt", finishedAt);
        payload.put("durationSeconds", durationSeconds);
        if (distanceKm != null) {
            payload.put("distanceKm", distanceKm);
        }
        payload.put("preliminaryCost", Map.of("amount", costEur, "currency", "EUR"));
        return event(eventId, ts, "RideFinished", payload);
    }

    static TrustedEvent vehicleBatteryLow(
            String eventId, String ts, String vehicleId, String vehicleType, String zoneId) {
        return event(eventId, ts, "VehicleBatteryLow", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "batteryLevel", 10,
                "threshold", 15,
                "zoneId", zoneId));
    }

    static TrustedEvent vehicleWithdrawn(
            String eventId,
            String ts,
            String vehicleId,
            String vehicleType,
            String orderId,
            String reason,
            String zoneId) {
        return event(eventId, ts, "VehicleWithdrawnForMaintenance", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "maintenanceOrderId", orderId,
                "reason", reason,
                "zoneId", zoneId));
    }

    static TrustedEvent vehicleReturned(
            String eventId,
            String ts,
            String vehicleId,
            String vehicleType,
            String orderId,
            List<String> workPerformed,
            String zoneId,
            long outOfServiceSeconds) {
        return event(eventId, ts, "VehicleReturnedToService", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "maintenanceOrderId", orderId,
                "workPerformed", workPerformed,
                "zoneId", zoneId,
                "outOfServiceSeconds", outOfServiceSeconds));
    }

    static TrustedEvent vehicleRetired(String eventId, String ts, String vehicleId, String vehicleType) {
        return event(eventId, ts, "VehicleRetired", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", vehicleType,
                "reason", "End of life"));
    }

    static TrustedEvent relocationCreated(
            String eventId,
            String ts,
            String orderId,
            String sourceZoneId,
            String targetZoneId,
            String vehicleType,
            int quantity,
            String strategy) {
        return event(eventId, ts, "RelocationOrderCreated", Map.of(
                "relocationOrderId", orderId,
                "sourceZoneId", sourceZoneId,
                "targetZoneId", targetZoneId,
                "vehicleType", vehicleType,
                "quantity", quantity,
                "strategy", strategy));
    }

    static TrustedEvent relocationCompleted(
            String eventId,
            String ts,
            String orderId,
            String sourceZoneId,
            String targetZoneId,
            String vehicleType,
            List<String> vehicleIds,
            String createdAt,
            String completedAt,
            long delaySeconds) {
        return event(eventId, ts, "RelocationOrderCompleted", Map.of(
                "relocationOrderId", orderId,
                "sourceZoneId", sourceZoneId,
                "targetZoneId", targetZoneId,
                "vehicleType", vehicleType,
                "vehicleIds", vehicleIds,
                "createdAt", createdAt,
                "completedAt", completedAt,
                "delaySeconds", delaySeconds));
    }
}
