package com.urbanmove.rides.infrastructure.in.http;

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
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validador estricto de peticiones HTTP de `rides` que acumula todos los errores juntos conforme a RFC 7807. */
public final class RequestParser {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;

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
            if (object.has("reservationId")) {
                JsonNode resNode = object.get("reservationId");
                if (resNode == null || !resNode.isTextual()) {
                    errors.add(new ApiProblem.FieldError("reservationId", "must be a string"));
                } else {
                    switch (ReservationId.parse(resNode.asText())) {
                        case ParseResult.Valid<ReservationId>(var valid) -> reservationId = Optional.of(valid);
                        case ParseResult.Invalid<ReservationId>(var reason) ->
                                errors.add(new ApiProblem.FieldError("reservationId", reason));
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedStartRide(vehicleId, reservationId, idempotencyKey);
    }

    public ParsedFinishRide parseFinishRide(
            String rawRideId, String rawBody, String idempotencyKeyHeader) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        RideId rideId = null;
        switch (RideId.parse(rawRideId)) {
            case ParseResult.Valid<RideId>(var valid) -> rideId = valid;
            case ParseResult.Invalid<RideId>(var reason) ->
                    errors.add(new ApiProblem.FieldError("rideId", reason));
        }
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);
        ObjectNode object = tryParseObject(rawBody, errors);
        ZoneId destinationZoneId = null;
        Optional<DistanceKm> distanceKm = Optional.empty();

        if (object != null) {
            checkUnknownFields(object, FINISH_FIELDS, errors);
            destinationZoneId = parseRequiredStringField(object, "destinationZoneId", ZoneId::parse, errors);
            if (object.has("distanceKm")) {
                JsonNode distanceNode = object.get("distanceKm");
                if (distanceNode == null || !distanceNode.isNumber()) {
                    errors.add(new ApiProblem.FieldError("distanceKm", "must be a number >= 0"));
                } else {
                    BigDecimal value = distanceNode.decimalValue();
                    switch (DistanceKm.parse(value)) {
                        case ParseResult.Valid<DistanceKm>(var valid) -> distanceKm = Optional.of(valid);
                        case ParseResult.Invalid<DistanceKm>(var reason) ->
                                errors.add(new ApiProblem.FieldError("distanceKm", reason));
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedFinishRide(rideId, destinationZoneId, distanceKm, idempotencyKey);
    }

    public RideId parseRideId(String rawRideId) {
        return switch (RideId.parse(rawRideId)) {
            case ParseResult.Valid<RideId>(var valid) -> valid;
            case ParseResult.Invalid<RideId>(var reason) -> throw ApiProblem.validation("rideId", reason);
        };
    }

    public ParsedListQuery parseListQuery(
            String statusParam,
            String userIdParam,
            String vehicleIdParam,
            String originZoneIdParam,
            String destinationZoneIdParam,
            String limitParam,
            String cursorParam) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();

        Set<ListRides.StateFilter> statuses = EnumSet.noneOf(ListRides.StateFilter.class);
        if (statusParam != null) {
            if (statusParam.isBlank()) {
                errors.add(new ApiProblem.FieldError(
                        "status", "must be a comma-separated list of: ACTIVE, FINISHED"));
            } else {
                for (String rawPart : statusParam.split(",", -1)) {
                    String token = rawPart.trim();
                    switch (token) {
                        case "ACTIVE" -> statuses.add(ListRides.StateFilter.ACTIVE);
                        case "FINISHED" -> statuses.add(ListRides.StateFilter.FINISHED);
                        default -> errors.add(new ApiProblem.FieldError(
                                "status", "invalid status '" + token + "'; allowed: ACTIVE, FINISHED"));
                    }
                }
            }
        }

        Optional<UserId> userId = parseOptionalQuery(userIdParam, "userId", UserId::parse, errors);
        Optional<VehicleId> vehicleId = parseOptionalQuery(vehicleIdParam, "vehicleId", VehicleId::parse, errors);
        Optional<ZoneId> originZoneId = parseOptionalQuery(originZoneIdParam, "originZoneId", ZoneId::parse, errors);
        Optional<ZoneId> destinationZoneId =
                parseOptionalQuery(destinationZoneIdParam, "destinationZoneId", ZoneId::parse, errors);

        int limit = DEFAULT_LIMIT;
        if (limitParam != null) {
            try {
                limit = Integer.parseInt(limitParam.trim());
                if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
                    errors.add(new ApiProblem.FieldError(
                            "limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT));
                }
            } catch (NumberFormatException e) {
                errors.add(new ApiProblem.FieldError(
                        "limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT));
            }
        }

        Optional<String> cursor = Optional.empty();
        if (cursorParam != null) {
            if (cursorParam.isBlank()) {
                errors.add(new ApiProblem.FieldError("cursor", "must not be blank"));
            } else {
                cursor = Optional.of(cursorParam);
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedListQuery(
                Set.copyOf(statuses), userId, vehicleId, originZoneId, destinationZoneId, limit, cursor);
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

    private static <T> Optional<T> parseOptionalQuery(
            String raw,
            String field,
            java.util.function.Function<String, ParseResult<T>> parser,
            List<ApiProblem.FieldError> errors) {
        if (raw == null) {
            return Optional.empty();
        }
        return switch (parser.apply(raw)) {
            case ParseResult.Valid<T>(var valid) -> Optional.of(valid);
            case ParseResult.Invalid<T>(var reason) -> {
                errors.add(new ApiProblem.FieldError(field, reason));
                yield Optional.empty();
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
            VehicleId vehicleId, Optional<ReservationId> reservationId, UUID idempotencyKey) {
    }

    public record ParsedFinishRide(
            RideId rideId, ZoneId destinationZoneId, Optional<DistanceKm> distanceKm, UUID idempotencyKey) {
    }

    public record ParsedListQuery(
            Set<ListRides.StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> originZoneId,
            Optional<ZoneId> destinationZoneId,
            int limit,
            Optional<String> cursor) {
    }
}
