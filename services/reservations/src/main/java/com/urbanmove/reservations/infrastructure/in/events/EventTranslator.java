package com.urbanmove.reservations.infrastructure.in.events;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Capa anticorrupción que traduce sobres JSON de SQS a comandos `RideStarted` o `RideFinished` validados. */
public final class EventTranslator {

    private static final String RIDE_STARTED = "RideStarted";
    private static final String RIDE_FINISHED = "RideFinished";
    private static final String EXPECTED_SOURCE = "urbanmove.rides";
    private static final Pattern SCHEMA_VERSION_PATTERN = Pattern.compile("^1\\.\\d+\\.\\d+$");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public EventTranslator(ObjectMapper json) {
        Objects.requireNonNull(json, "json");
        this.json = json.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** Evento traducido listo para despacharse al puerto de entrada correspondiente. */
    public sealed interface TranslatedEvent
            permits TranslatedEvent.RideStarted, TranslatedEvent.RideFinished {

        record RideStarted(ApplyRideStarted.Command command) implements TranslatedEvent {
        }

        record RideFinished(ApplyRideFinished.Command command) implements TranslatedEvent {
        }
    }

    /** Señala un mensaje JSON corrupto o que incumple el contrato AsyncAPI de los eventos consumidos. */
    public static final class MalformedEventException extends RuntimeException {

        public MalformedEventException(String message) {
            super(message);
        }

        public MalformedEventException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public Optional<String> extractCorrelationId(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode correlation = root.get("correlationId");
            if (correlation == null || !correlation.isTextual()) {
                return Optional.empty();
            }
            String trimmed = correlation.asText().trim();
            if (!CANONICAL_UUID.matcher(trimmed).matches()) {
                return Optional.empty();
            }
            return Optional.of(UUID.fromString(trimmed).toString());
        } catch (IOException | IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public Optional<TranslatedEvent> translate(String body) {
        if (body == null || body.isBlank()) {
            throw new MalformedEventException("Event body must not be blank");
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (IOException e) {
            throw new MalformedEventException("Invalid JSON event body", e);
        }
        if (root == null || !root.isObject()) {
            throw new MalformedEventException("Event envelope must be a JSON object");
        }

        String eventType = requiredText(root, "eventType");
        if (!RIDE_STARTED.equals(eventType) && !RIDE_FINISHED.equals(eventType)) {
            return Optional.empty();
        }

        UUID eventId = parseUuid(requiredText(root, "eventId"), "eventId");
        parseInstant(requiredText(root, "timestamp"), "timestamp");
        UUID correlationId = parseUuid(requiredText(root, "correlationId"), "correlationId");

        String schemaVersion = requiredText(root, "schemaVersion");
        if (!SCHEMA_VERSION_PATTERN.matcher(schemaVersion).matches()) {
            throw new MalformedEventException("Field 'schemaVersion' must match ^1\\.\\d+\\.\\d+$");
        }

        String source = requiredText(root, "source");
        if (!EXPECTED_SOURCE.equals(source)) {
            throw new MalformedEventException(
                    "Invalid source for " + eventType + ": expected '" + EXPECTED_SOURCE + "'");
        }

        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new MalformedEventException("Missing or invalid payload object");
        }

        if (RIDE_STARTED.equals(eventType)) {
            return Optional.of(translateRideStarted(eventId, correlationId, payload));
        }
        return Optional.of(translateRideFinished(eventId, correlationId, payload));
    }

    private static TranslatedEvent.RideStarted translateRideStarted(
            UUID eventId, UUID correlationId, JsonNode payload) {
        RideId rideId = parseDomain(RideId.parse(requiredText(payload, "rideId")), "payload.rideId");
        VehicleId vehicleId = parseDomain(VehicleId.parse(requiredText(payload, "vehicleId")), "payload.vehicleId");
        VehicleType vehicleType =
                parseDomain(VehicleType.parse(requiredText(payload, "vehicleType")), "payload.vehicleType");
        UserId userId = parseDomain(UserId.parse(requiredText(payload, "userId")), "payload.userId");
        ZoneId originZoneId =
                parseDomain(ZoneId.parse(requiredText(payload, "originZoneId")), "payload.originZoneId");
        Instant startedAt = parseInstant(requiredText(payload, "startedAt"), "payload.startedAt");

        if (!payload.has("reservationId")) {
            throw new MalformedEventException("Missing required field 'payload.reservationId'");
        }
        JsonNode resNode = payload.get("reservationId");
        Optional<ReservationId> reservationId;
        if (resNode == null || resNode.isNull()) {
            reservationId = Optional.empty();
        } else if (resNode.isTextual()) {
            reservationId = Optional.of(
                    parseDomain(ReservationId.parse(resNode.asText()), "payload.reservationId"));
        } else {
            throw new MalformedEventException("Field 'payload.reservationId' must be a string or null");
        }

        return new TranslatedEvent.RideStarted(new ApplyRideStarted.Command(
                eventId,
                rideId,
                vehicleId,
                vehicleType,
                userId,
                reservationId,
                originZoneId,
                startedAt,
                correlationId));
    }

    private static TranslatedEvent.RideFinished translateRideFinished(
            UUID eventId, UUID correlationId, JsonNode payload) {
        RideId rideId = parseDomain(RideId.parse(requiredText(payload, "rideId")), "payload.rideId");
        VehicleId vehicleId = parseDomain(VehicleId.parse(requiredText(payload, "vehicleId")), "payload.vehicleId");
        parseDomain(VehicleType.parse(requiredText(payload, "vehicleType")), "payload.vehicleType");
        parseDomain(UserId.parse(requiredText(payload, "userId")), "payload.userId");
        parseDomain(ZoneId.parse(requiredText(payload, "originZoneId")), "payload.originZoneId");
        parseDomain(ZoneId.parse(requiredText(payload, "destinationZoneId")), "payload.destinationZoneId");
        parseInstant(requiredText(payload, "startedAt"), "payload.startedAt");
        Instant finishedAt = parseInstant(requiredText(payload, "finishedAt"), "payload.finishedAt");

        return new TranslatedEvent.RideFinished(
                new ApplyRideFinished.Command(eventId, rideId, vehicleId, finishedAt, correlationId));
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new MalformedEventException("Missing or invalid field '" + field + "'");
        }
        return value.asText();
    }

    private static UUID parseUuid(String raw, String field) {
        if (!CANONICAL_UUID.matcher(raw).matches()) {
            throw new MalformedEventException("Field '" + field + "' must be a valid UUID");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new MalformedEventException("Field '" + field + "' must be a valid UUID", e);
        }
    }

    private static Instant parseInstant(String raw, String field) {
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            throw new MalformedEventException("Field '" + field + "' must be a valid ISO-8601 instant", e);
        }
    }

    private static <T> T parseDomain(ParseResult<T> result, String field) {
        return switch (result) {
            case ParseResult.Valid<T>(T value) -> value;
            case ParseResult.Invalid<T>(String reason) ->
                    throw new MalformedEventException("Invalid field '" + field + "': " + reason);
        };
    }
}
