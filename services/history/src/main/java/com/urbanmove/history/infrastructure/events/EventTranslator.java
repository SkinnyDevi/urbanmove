package com.urbanmove.history.infrastructure.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.urbanmove.history.application.IncomingHistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.domain.ZoneRef;

/** Traduce el JSON de un evento del bus al modelo de history (capa anticorrupción). */
public final class EventTranslator {
    private static final Pattern SOURCE_FORMAT = Pattern.compile("^urbanmove\\.[a-z-]+$");
    private static final Pattern VERSION_FORMAT = Pattern.compile("^\\d+\\.\\d+\\.\\d+$");

    private final ObjectMapper json;

    public EventTranslator(ObjectMapper json) {
        this.json = Objects.requireNonNull(json);
    }

    public static final class MalformedEventException extends RuntimeException {
        public MalformedEventException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public Optional<IncomingHistoryEvent> translate(String body) {
        try {
            if (body == null || body.isBlank()) 
                throw new MalformedEventException("Empty event body", null);
            
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) 
                throw new MalformedEventException("Event body must be a JSON object", null);
            
            String rawType = text(root, "eventType");
            Optional<HistoryEventType> maybeType = HistoryEventType.fromName(rawType);
            if (maybeType.isEmpty()) 
                return Optional.empty();
            

            HistoryEventType eventType = maybeType.get();
            UUID eventId = UUID.fromString(text(root, "eventId"));
            UUID correlationId = UUID.fromString(text(root, "correlationId"));
            Instant timestamp = Instant.parse(text(root, "timestamp"));
            String source = matchingText(root, "source", SOURCE_FORMAT);
            String schemaVersion = matchingText(root, "schemaVersion", VERSION_FORMAT);

            JsonNode payload = root.get("payload");
            if (payload == null || !payload.isObject()) 
                throw new MalformedEventException("Missing or non-object 'payload'", null);
            
            String payloadJson = json.writeValueAsString(payload);

            return Optional.of(project(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId, payload, payloadJson));
        } catch (MalformedEventException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new MalformedEventException("Malformed event: " + e.getMessage(), e);
        }
    }

    private static IncomingHistoryEvent project(UUID eventId, Instant timestamp, String source,
                                                HistoryEventType eventType, String schemaVersion, UUID correlationId,
                                                JsonNode p, String payloadJson) {
        return switch (eventType) {
            case VehiclePurchased -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), null, zone(p, "initialZoneId"), payloadJson);
            case VehicleReserved, ReservationCancelled, ReservationExpired -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), user(p), zone(p, "zoneId"), payloadJson);
            case RideStarted -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), user(p), zone(p, "originZoneId"), payloadJson);
            case RideFinished -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), user(p), zone(p, "destinationZoneId"), payloadJson);
            case VehicleBatteryLow, VehicleWithdrawnForMaintenance, VehicleReturnedToService -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), null, zone(p, "zoneId"), payloadJson);
            case RelocationOrderCreated -> new IncomingHistoryEvent(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    null, List.of(), null, zone(p, "targetZoneId"), payloadJson);
            case RelocationOrderCompleted -> new IncomingHistoryEvent(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    null, vehicleList(p), null, zone(p, "targetZoneId"), payloadJson);
            case VehicleRetired -> singleVehicle(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId,
                    vehicle(p), null, ZoneRef.NONE, payloadJson);
        };
    }

    private static IncomingHistoryEvent singleVehicle(UUID eventId, Instant timestamp, String source,
                                                      HistoryEventType eventType, String schemaVersion,
                                                      UUID correlationId, VehicleId vehicleId, UserId userId,
                                                      ZoneRef zoneRef, String payloadJson) {
        return new IncomingHistoryEvent(
                eventId, timestamp, source, eventType, schemaVersion, correlationId,
                vehicleId, List.of(vehicleId), userId, zoneRef, payloadJson);
    }

    private static VehicleId vehicle(JsonNode payload) {
        return new VehicleId(text(payload, "vehicleId"));
    }

    private static UserId user(JsonNode payload) {
        return new UserId(text(payload, "userId"));
    }

    private static ZoneRef zone(JsonNode payload, String field) {
        return new ZoneId(text(payload, field));
    }

    private static List<VehicleId> vehicleList(JsonNode payload) {
        JsonNode ids = payload.get("vehicleIds");
        if (ids == null || !ids.isArray() || ids.isEmpty()) {
            throw new MalformedEventException("Missing or empty 'vehicleIds'", null);
        }
        List<VehicleId> result = new ArrayList<>(ids.size());
        for (JsonNode id : ids) {
            if (!id.isTextual() || id.asText().isBlank()) {
                throw new MalformedEventException("Invalid entry in 'vehicleIds'", null);
            }
            result.add(new VehicleId(id.asText()));
        }
        return List.copyOf(result);
    }

    private static String matchingText(JsonNode node, String field, Pattern pattern) {
        String value = text(node, field);
        if (!pattern.matcher(value).matches()) {
            throw new MalformedEventException("Invalid format for '" + field + "': " + value, null);
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new MalformedEventException("Missing field '" + field + "'", null);
        }
        return value.asText();
    }
}
