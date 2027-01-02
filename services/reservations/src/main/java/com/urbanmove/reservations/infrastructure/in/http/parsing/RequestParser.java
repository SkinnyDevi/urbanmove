package com.urbanmove.reservations.infrastructure.in.http.parsing;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validador estricto de peticiones HTTP que acumula todos los errores juntos conforme a RFC 7807. */
public final class RequestParser {

    public static final int DEFAULT_MAX_BATCH_SIZE = 50;
    public static final int MIN_BATCH_SIZE = 1;
    public static final int MAX_BATCH_SIZE = 200;

    private static final Set<String> CREATE_FIELDS = Set.of("vehicleId");
    private static final Set<String> CANCEL_FIELDS = Set.of("reason");
    private static final Set<String> EXPIRE_FIELDS = Set.of("maxBatchSize");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public RequestParser(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json")
                .copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    public ParsedCreateReservation parseCreateReservation(String rawBody, String idempotencyKeyHeader) {
        FieldErrors errors = new FieldErrors();
        UUID idempotencyKey = idempotencyKey(idempotencyKeyHeader, errors);
        Optional<VehicleId> vehicleId = JsonBody.read(json, rawBody, CREATE_FIELDS, errors)
                .flatMap(body -> body.requiredText("vehicleId", VehicleId::parse));
        errors.throwIfAny();
        return new ParsedCreateReservation(vehicleId.orElseThrow(), idempotencyKey);
    }

    /** El cuerpo es opcional. */
    public ParsedCancelReservation parseCancelReservation(
            String rawReservationId, String rawBody, String idempotencyKeyHeader) {
        FieldErrors errors = new FieldErrors();
        ReservationId reservationId = errors.collect(ReservationId.parse(rawReservationId), "reservationId");
        UUID idempotencyKey = idempotencyKey(idempotencyKeyHeader, errors);
        Optional<CancellationReason> reason = rawBody == null || rawBody.isBlank()
                ? Optional.empty()
                : JsonBody.read(json, rawBody, CANCEL_FIELDS, errors)
                        .flatMap(body -> body.optionalText("reason", CancellationReason::parseUserReason));
        errors.throwIfAny();
        return new ParsedCancelReservation(reservationId, reason, idempotencyKey);
    }

    /** El cuerpo es opcional. */
    public int parseExpireReservations(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return DEFAULT_MAX_BATCH_SIZE;
        }
        FieldErrors errors = new FieldErrors();
        Optional<Integer> maxBatchSize = JsonBody.read(json, rawBody, EXPIRE_FIELDS, errors)
                .flatMap(body -> body.optionalInteger("maxBatchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE));
        errors.throwIfAny();
        return maxBatchSize.orElse(DEFAULT_MAX_BATCH_SIZE);
    }

    public ReservationId parseReservationId(String rawReservationId) {
        return valueOf(ReservationId.parse(rawReservationId), "reservationId");
    }

    public VehicleId parseVehicleId(String rawVehicleId) {
        return valueOf(VehicleId.parse(rawVehicleId), "vehicleId");
    }

    private static <T> T valueOf(ParseResult<T> result, String field) {
        return switch (result) {
            case ParseResult.Valid<T>(var valid) -> valid;
            case ParseResult.Invalid<T>(var reason) -> throw ApiProblem.validation(field, reason);
        };
    }

    private static UUID idempotencyKey(String header, FieldErrors errors) {
        if (header == null || header.isBlank()) {
            errors.add("Idempotency-Key", "is required");
            return null;
        }
        String trimmed = header.trim();
        if (!CANONICAL_UUID.matcher(trimmed).matches()) {
            errors.add("Idempotency-Key", "must be a valid UUID");
            return null;
        }
        return UUID.fromString(trimmed);
    }

    /** Petición validada de `POST /reservations`. */
    public record ParsedCreateReservation(VehicleId vehicleId, UUID idempotencyKey) {}

    /** Petición validada de `POST /reservations/{reservationId}/cancel`. */
    public record ParsedCancelReservation(
            ReservationId reservationId, Optional<CancellationReason> reason, UUID idempotencyKey) {}
}
