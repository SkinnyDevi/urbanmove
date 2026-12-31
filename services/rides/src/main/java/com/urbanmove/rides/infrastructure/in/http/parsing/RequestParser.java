package com.urbanmove.rides.infrastructure.in.http.parsing;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.rides.architecture.model.ParseResult;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.infrastructure.in.http.answer.ApiProblem;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validador estricto de peticiones HTTP de `rides` que acumula todos los errores juntos conforme a RFC 7807. */
public final class RequestParser {

    private static final Set<String> START_FIELDS = Set.of("vehicleId", "reservationId");
    private static final Set<String> FINISH_FIELDS = Set.of("destinationZoneId", "distanceKm");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public RequestParser(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json")
                .copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    public ParsedStartRide parseStartRide(String rawBody, String idempotencyKeyHeader) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);
        ObjectNode object = tryParseObject(rawBody, errors);
        VehicleId vehicleId = null;
        Optional<ReservationId> reservationId = Optional.empty();

        if (object != null) {
            checkUnknownFields(object, START_FIELDS, errors);
            vehicleId = parseRequiredStringField(object, "vehicleId", VehicleId::parse, errors);
            reservationId = reservationIdOf(object, errors);
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedStartRide(vehicleId, reservationId, idempotencyKey);
    }

    public ParsedFinishRide parseFinishRide(
            String rawRideId, String rawBody, String idempotencyKeyHeader) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        RideId rideId = rideIdOf(rawRideId, errors);
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);
        ObjectNode object = tryParseObject(rawBody, errors);
        ZoneId destinationZoneId = null;
        Optional<DistanceKm> distanceKm = Optional.empty();

        if (object != null) {
            checkUnknownFields(object, FINISH_FIELDS, errors);
            destinationZoneId = parseRequiredStringField(object, "destinationZoneId", ZoneId::parse, errors);
            distanceKm = distanceOf(object, errors);
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedFinishRide(rideId, destinationZoneId, distanceKm, idempotencyKey);
    }

    public RideId parseRideId(String rawRideId) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        RideId rideId = rideIdOf(rawRideId, errors);
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return rideId;
    }

    private static RideId rideIdOf(String raw, List<ApiProblem.FieldError> errors) {
        return switch (RideId.parse(raw)) {
            case ParseResult.Valid<RideId>(var valid) -> valid;
            case ParseResult.Invalid<RideId>(var reason) -> {
                errors.add(new ApiProblem.FieldError("rideId", reason));
                yield null;
            }
        };
    }

    private static Optional<ReservationId> reservationIdOf(ObjectNode object, List<ApiProblem.FieldError> errors) {
        if (!object.has("reservationId")) {
            return Optional.empty();
        }
        JsonNode node = object.get("reservationId");
        if (node == null || !node.isTextual()) {
            errors.add(new ApiProblem.FieldError("reservationId", "must be a string"));
            return Optional.empty();
        }
        return switch (ReservationId.parse(node.asText())) {
            case ParseResult.Valid<ReservationId>(var valid) -> Optional.of(valid);
            case ParseResult.Invalid<ReservationId>(var reason) -> {
                errors.add(new ApiProblem.FieldError("reservationId", reason));
                yield Optional.empty();
            }
        };
    }

    private static Optional<DistanceKm> distanceOf(ObjectNode object, List<ApiProblem.FieldError> errors) {
        if (!object.has("distanceKm")) {
            return Optional.empty();
        }
        JsonNode node = object.get("distanceKm");
        if (node == null || !node.isNumber()) {
            errors.add(new ApiProblem.FieldError("distanceKm", "must be a number >= 0"));
            return Optional.empty();
        }
        return switch (DistanceKm.parse(node.decimalValue())) {
            case ParseResult.Valid<DistanceKm>(var valid) -> Optional.of(valid);
            case ParseResult.Invalid<DistanceKm>(var reason) -> {
                errors.add(new ApiProblem.FieldError("distanceKm", reason));
                yield Optional.empty();
            }
        };
    }

    private ObjectNode tryParseObject(String rawBody, List<ApiProblem.FieldError> errors) {
        if (rawBody == null || rawBody.isBlank()) {
            errors.add(new ApiProblem.FieldError("body", "must be a JSON object"));
            return null;
        }
        try {
            JsonNode node = json.readTree(rawBody);
            if (node == null || !node.isObject()) {
                errors.add(new ApiProblem.FieldError("body", "must be a JSON object"));
                return null;
            }
            return (ObjectNode) node;
        } catch (JsonProcessingException e) {
            errors.add(new ApiProblem.FieldError("body", "must be valid JSON"));
            return null;
        }
    }

    private static void checkUnknownFields(
            ObjectNode object, Set<String> allowed, List<ApiProblem.FieldError> errors) {
        Iterator<String> names = object.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!allowed.contains(field)) {
                errors.add(new ApiProblem.FieldError(field, "unknown field"));
            }
        }
    }

    private static <T> T parseRequiredStringField(
            ObjectNode object,
            String field,
            java.util.function.Function<String, ParseResult<T>> parser,
            List<ApiProblem.FieldError> errors) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            errors.add(new ApiProblem.FieldError(field, "is required"));
            return null;
        }
        if (!node.isTextual()) {
            errors.add(new ApiProblem.FieldError(field, "must be a string"));
            return null;
        }
        return switch (parser.apply(node.asText())) {
            case ParseResult.Valid<T>(var valid) -> valid;
            case ParseResult.Invalid<T>(var reason) -> {
                errors.add(new ApiProblem.FieldError(field, reason));
                yield null;
            }
        };
    }

    private static UUID parseRequiredUuid(
            String raw, String field, List<ApiProblem.FieldError> errors) {
        if (raw == null || raw.isBlank()) {
            errors.add(new ApiProblem.FieldError(field, "is required"));
            return null;
        }
        String trimmed = raw.trim();
        if (!CANONICAL_UUID.matcher(trimmed).matches()) {
            errors.add(new ApiProblem.FieldError(field, "must be a valid UUID"));
            return null;
        }
        return UUID.fromString(trimmed);
    }

    public record ParsedStartRide(
            VehicleId vehicleId, Optional<ReservationId> reservationId, UUID idempotencyKey) {}

    public record ParsedFinishRide(
            RideId rideId, ZoneId destinationZoneId, Optional<DistanceKm> distanceKm, UUID idempotencyKey) {}
}
