package com.urbanmove.rides.infrastructure.in.http.parsing;

import com.urbanmove.rides.architecture.model.ParseResult;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.infrastructure.in.http.answer.ApiProblem;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Traduce los parámetros de `GET /rides`, acumulando todos los errores conforme a RFC 7807. */
public final class QueryParser {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;

    private QueryParser() {
    }

    public static ParsedListQuery parseListQuery(Function<String, String> queryParam) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        ParsedListQuery query = new ParsedListQuery(
                statuses(queryParam.apply("status"), errors),
                optional(queryParam, "userId", UserId::parse, errors),
                optional(queryParam, "vehicleId", VehicleId::parse, errors),
                optional(queryParam, "originZoneId", ZoneId::parse, errors),
                optional(queryParam, "destinationZoneId", ZoneId::parse, errors),
                limit(queryParam.apply("limit"), errors),
                cursor(queryParam.apply("cursor"), errors));
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return query;
    }

    private static Set<ListRides.StateFilter> statuses(String raw, List<ApiProblem.FieldError> errors) {
        Set<ListRides.StateFilter> statuses = EnumSet.noneOf(ListRides.StateFilter.class);
        if (raw == null) {
            return statuses;
        }
        if (raw.isBlank()) {
            errors.add(new ApiProblem.FieldError("status", "must be a comma-separated list of: ACTIVE, FINISHED"));
            return statuses;
        }
        for (String part : raw.split(",", -1)) {
            String token = part.trim();
            switch (token) {
                case "ACTIVE" -> statuses.add(ListRides.StateFilter.ACTIVE);
                case "FINISHED" -> statuses.add(ListRides.StateFilter.FINISHED);
                default -> errors.add(new ApiProblem.FieldError(
                        "status", "invalid status '" + token + "'; allowed: ACTIVE, FINISHED"));
            }
        }
        return statuses;
    }

    private static <T> Optional<T> optional(
            Function<String, String> queryParam,
            String field,
            Function<String, ParseResult<T>> parser,
            List<ApiProblem.FieldError> errors) {
        String raw = queryParam.apply(field);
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

    private static int limit(String raw, List<ApiProblem.FieldError> errors) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        try {
            int limit = Integer.parseInt(raw.trim());
            if (limit >= MIN_LIMIT && limit <= MAX_LIMIT) {
                return limit;
            }
        } catch (NumberFormatException notANumber) {
            // Se informa igual que un número fuera de rango.
        }
        errors.add(new ApiProblem.FieldError(
                "limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT));
        return DEFAULT_LIMIT;
    }

    private static Optional<String> cursor(String raw, List<ApiProblem.FieldError> errors) {
        if (raw != null && raw.isBlank()) {
            errors.add(new ApiProblem.FieldError("cursor", "must not be blank"));
            return Optional.empty();
        }
        return Optional.ofNullable(raw);
    }

    /** Filtros y paginación ya validados. */
    public record ParsedListQuery(
            Set<ListRides.StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> originZoneId,
            Optional<ZoneId> destinationZoneId,
            int limit,
            Optional<String> cursor) {}
}
