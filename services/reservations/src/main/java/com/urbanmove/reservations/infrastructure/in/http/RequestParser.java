package com.urbanmove.reservations.infrastructure.in.http;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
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

/** Validador estricto de peticiones HTTP que acumula todos los errores juntos conforme a RFC 7807. */
public final class RequestParser {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;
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
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);
        ObjectNode object = tryParseObject(rawBody, errors);
        VehicleId vehicleId = null;

        if (object != null) {
            checkUnknownFields(object, CREATE_FIELDS, errors);
            vehicleId = parseRequiredStringField(object, "vehicleId", VehicleId::parse, errors);
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedCreateReservation(vehicleId, idempotencyKey);
    }

    public ParsedCancelReservation parseCancelReservation(
            String rawReservationId, String rawBody, String idempotencyKeyHeader) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        ReservationId reservationId = null;
        switch (ReservationId.parse(rawReservationId)) {
            case ParseResult.Valid<ReservationId>(var valid) -> reservationId = valid;
            case ParseResult.Invalid<ReservationId>(var reason) ->
                    errors.add(new ApiProblem.FieldError("reservationId", reason));
        }
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);

        Optional<CancellationReason> reason = Optional.empty();
        if (rawBody != null && !rawBody.isBlank()) {
            ObjectNode object = tryParseObject(rawBody, errors);
            if (object != null) {
                checkUnknownFields(object, CANCEL_FIELDS, errors);
                if (object.has("reason")) {
                    JsonNode reasonNode = object.get("reason");
                    if (reasonNode == null || !reasonNode.isTextual()) {
                        errors.add(new ApiProblem.FieldError("reason", "must be a string"));
                    } else {
                        switch (CancellationReason.parseUserReason(reasonNode.asText())) {
                            case ParseResult.Valid<CancellationReason>(var valid) -> reason = Optional.of(valid);
                            case ParseResult.Invalid<CancellationReason>(var err) ->
                                    errors.add(new ApiProblem.FieldError("reason", err));
                        }
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedCancelReservation(reservationId, reason, idempotencyKey);
    }

    public int parseExpireReservations(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return DEFAULT_MAX_BATCH_SIZE;
        }
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        ObjectNode object = tryParseObject(rawBody, errors);
        int maxBatchSize = DEFAULT_MAX_BATCH_SIZE;

        if (object != null) {
            checkUnknownFields(object, EXPIRE_FIELDS, errors);
            if (object.has("maxBatchSize")) {
                JsonNode node = object.get("maxBatchSize");
                Optional<Long> exactInteger = tryExactInteger(node);
                if (exactInteger.isEmpty()) {
                    errors.add(new ApiProblem.FieldError(
                            "maxBatchSize",
                            "must be an integer between " + MIN_BATCH_SIZE + " and " + MAX_BATCH_SIZE));
                } else {
                    long value = exactInteger.get();
                    if (value < MIN_BATCH_SIZE || value > MAX_BATCH_SIZE) {
                        errors.add(new ApiProblem.FieldError(
                                "maxBatchSize",
                                "must be an integer between " + MIN_BATCH_SIZE + " and " + MAX_BATCH_SIZE));
                    } else {
                        maxBatchSize = (int) value;
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return maxBatchSize;
    }

    private static Optional<Long> tryExactInteger(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return Optional.empty();
        }
        if (node.isIntegralNumber()) {
            return node.canConvertToLong() ? Optional.of(node.longValue()) : Optional.empty();
        }
        try {
            BigDecimal decimal = node.decimalValue();
            return Optional.of(decimal.longValueExact());
        } catch (ArithmeticException ignored) {
            return Optional.empty();
        }
    }

    public ReservationId parseReservationId(String rawReservationId) {
        return switch (ReservationId.parse(rawReservationId)) {
            case ParseResult.Valid<ReservationId>(var valid) -> valid;
            case ParseResult.Invalid<ReservationId>(var reason) ->
                    throw ApiProblem.validation("reservationId", reason);
        };
    }

    public VehicleId parseVehicleId(String rawVehicleId) {
        return switch (VehicleId.parse(rawVehicleId)) {
            case ParseResult.Valid<VehicleId>(var valid) -> valid;
            case ParseResult.Invalid<VehicleId>(var reason) ->
                    throw ApiProblem.validation("vehicleId", reason);
        };
    }

    public ParsedListQuery parseListQuery(
            String statusParam,
            String userIdParam,
            String vehicleIdParam,
            String zoneIdParam,
            String limitParam,
            String cursorParam) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();

        Set<ListReservations.StateFilter> statuses = EnumSet.noneOf(ListReservations.StateFilter.class);
        if (statusParam != null) {
            if (statusParam.isBlank()) {
                errors.add(new ApiProblem.FieldError(
                        "status", "must be a comma-separated list of: ACTIVE, CANCELLED, EXPIRED, CONVERTED"));
            } else {
                String[] parts = statusParam.split(",", -1);
                for (String rawPart : parts) {
                    String token = rawPart.trim();
                    switch (token) {
                        case "ACTIVE" -> statuses.add(ListReservations.StateFilter.ACTIVE);
                        case "CANCELLED" -> statuses.add(ListReservations.StateFilter.CANCELLED);
                        case "EXPIRED" -> statuses.add(ListReservations.StateFilter.EXPIRED);
                        case "CONVERTED" -> statuses.add(ListReservations.StateFilter.CONVERTED);
                        default -> errors.add(new ApiProblem.FieldError(
                                "status",
                                "invalid status '" + token + "'; allowed: ACTIVE, CANCELLED, EXPIRED, CONVERTED"));
                    }
                }
            }
        }

        Optional<UserId> userId = Optional.empty();
        if (userIdParam != null) {
            switch (UserId.parse(userIdParam)) {
                case ParseResult.Valid<UserId>(var valid) -> userId = Optional.of(valid);
                case ParseResult.Invalid<UserId>(var reason) ->
                        errors.add(new ApiProblem.FieldError("userId", reason));
            }
        }

        Optional<VehicleId> vehicleId = Optional.empty();
        if (vehicleIdParam != null) {
            switch (VehicleId.parse(vehicleIdParam)) {
                case ParseResult.Valid<VehicleId>(var valid) -> vehicleId = Optional.of(valid);
                case ParseResult.Invalid<VehicleId>(var reason) ->
                        errors.add(new ApiProblem.FieldError("vehicleId", reason));
            }
        }

        Optional<ZoneId> zoneId = Optional.empty();
        if (zoneIdParam != null) {
            switch (ZoneId.parse(zoneIdParam)) {
                case ParseResult.Valid<ZoneId>(var valid) -> zoneId = Optional.of(valid);
                case ParseResult.Invalid<ZoneId>(var reason) ->
                        errors.add(new ApiProblem.FieldError("zoneId", reason));
            }
        }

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
        return new ParsedListQuery(Set.copyOf(statuses), userId, vehicleId, zoneId, limit, cursor);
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

    /** Petición validada de `POST /reservations`. */
    public record ParsedCreateReservation(VehicleId vehicleId, UUID idempotencyKey) {
    }

    /** Petición validada de `POST /reservations/{reservationId}/cancel`. */
    public record ParsedCancelReservation(
            ReservationId reservationId, Optional<CancellationReason> reason, UUID idempotencyKey) {
    }

    /** Parámetros validados de `GET /reservations`. */
    public record ParsedListQuery(
            Set<ListReservations.StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> zoneId,
            int limit,
            Optional<String> cursor) {
    }
}
