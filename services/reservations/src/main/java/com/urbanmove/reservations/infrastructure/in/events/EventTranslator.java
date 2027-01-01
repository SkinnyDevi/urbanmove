package com.urbanmove.reservations.infrastructure.in.events;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    private final ObjectMapper json;

    public EventTranslator(ObjectMapper json) {
        Objects.requireNonNull(json, "json");
        this.json = json.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** Evento traducido listo para despacharse al puerto de entrada correspondiente. */
    public sealed interface TranslatedEvent {

        record RideStarted(ApplyRideStarted.Command command) implements TranslatedEvent {}

        record RideFinished(ApplyRideFinished.Command command) implements TranslatedEvent {}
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
            return EventFields.canonicalUuid(correlation.asText().trim()).map(UUID::toString);
        } catch (IOException _) {
            return Optional.empty();
        }
    }

    public Optional<TranslatedEvent> translate(String body) {
        if (body == null || body.isBlank()) {
            throw new MalformedEventException("Event body must not be blank");
        }
        EventFields root = readEnvelope(body);
        String eventType = root.text("eventType");
        if (!RIDE_STARTED.equals(eventType) && !RIDE_FINISHED.equals(eventType)) {
            return Optional.empty();
        }
        Envelope envelope = validateEnvelope(root, eventType);
        if (RIDE_STARTED.equals(eventType)) {
            return Optional.of(translateRideStarted(envelope));
        }
        return Optional.of(translateRideFinished(envelope));
    }

    private EventFields readEnvelope(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (IOException e) {
            throw new MalformedEventException("Invalid JSON event body", e);
        }
        if (root == null || !root.isObject()) {
            throw new MalformedEventException("Event envelope must be a JSON object");
        }
        return EventFields.ofEnvelope(root);
    }

    private static Envelope validateEnvelope(EventFields root, String eventType) {
        UUID eventId = root.uuid("eventId");
        root.instant("timestamp");
        UUID correlationId = root.uuid("correlationId");

        String schemaVersion = root.text("schemaVersion");
        if (!SCHEMA_VERSION_PATTERN.matcher(schemaVersion).matches()) {
            throw new MalformedEventException("Field 'schemaVersion' must match ^1\\.\\d+\\.\\d+$");
        }

        String source = root.text("source");
        if (!EXPECTED_SOURCE.equals(source)) {
            throw new MalformedEventException(
                    "Invalid source for " + eventType + ": expected '" + EXPECTED_SOURCE + "'");
        }

        return new Envelope(eventId, correlationId, root.payload());
    }

    private static TranslatedEvent.RideStarted translateRideStarted(Envelope envelope) {
        EventFields payload = envelope.payload();
        RideId rideId = payload.value("rideId", RideId::parse);
        VehicleId vehicleId = payload.value("vehicleId", VehicleId::parse);
        VehicleType vehicleType = payload.value("vehicleType", VehicleType::parse);
        UserId userId = payload.value("userId", UserId::parse);
        ZoneId originZoneId = payload.value("originZoneId", ZoneId::parse);
        Instant startedAt = payload.instant("startedAt");
        Optional<ReservationId> reservationId = payload.nullableValue("reservationId", ReservationId::parse);

        return new TranslatedEvent.RideStarted(new ApplyRideStarted.Command(
                envelope.eventId(),
                rideId,
                vehicleId,
                vehicleType,
                userId,
                reservationId,
                originZoneId,
                startedAt,
                envelope.correlationId()));
    }

    private static TranslatedEvent.RideFinished translateRideFinished(Envelope envelope) {
        EventFields payload = envelope.payload();
        RideId rideId = payload.value("rideId", RideId::parse);
        VehicleId vehicleId = payload.value("vehicleId", VehicleId::parse);
        payload.value("vehicleType", VehicleType::parse);
        payload.value("userId", UserId::parse);
        payload.value("originZoneId", ZoneId::parse);
        payload.value("destinationZoneId", ZoneId::parse);
        payload.instant("startedAt");
        Instant finishedAt = payload.instant("finishedAt");

        return new TranslatedEvent.RideFinished(
                new ApplyRideFinished.Command(
                        envelope.eventId(), rideId, vehicleId, finishedAt, envelope.correlationId()));
    }

    /** Datos comunes del sobre ya validados. */
    private record Envelope(UUID eventId, UUID correlationId, EventFields payload) {}
}
