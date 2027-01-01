package com.urbanmove.reservations.infrastructure.in.http.parsing;

import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Traduce los parámetros de `GET /reservations`, acumulando todos los errores conforme a RFC 7807. */
public final class QueryParser {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;

    private static final String ALLOWED_STATES = "ACTIVE, CANCELLED, EXPIRED, CONVERTED";

    private QueryParser() {
    }

    public static ParsedListQuery parseListQuery(Function<String, String> queryParam) {
        FieldErrors errors = new FieldErrors();
        ParsedListQuery query = new ParsedListQuery(filter(queryParam, errors), page(queryParam, errors));
        errors.throwIfAny();
        return query;
    }

    private static ReservationFilter filter(Function<String, String> queryParam, FieldErrors errors) {
        return new ReservationFilter(
                states(queryParam.apply("status"), errors),
                optional(queryParam, "userId", UserId::parse, errors),
                optional(queryParam, "vehicleId", VehicleId::parse, errors),
                optional(queryParam, "zoneId", ZoneId::parse, errors));
    }

    private static PageRequest page(Function<String, String> queryParam, FieldErrors errors) {
        return new PageRequest(
                limit(queryParam.apply("limit"), errors),
                cursor(queryParam.apply("cursor"), errors));
    }

    private static Set<ReservationFilter.State> states(String raw, FieldErrors errors) {
        if (raw == null) {
            return Set.of();
        }
        if (raw.isBlank()) {
            errors.add("status", "must be a comma-separated list of: " + ALLOWED_STATES);
            return Set.of();
        }
        Set<ReservationFilter.State> states = EnumSet.noneOf(ReservationFilter.State.class);
        for (String part : raw.split(",", -1)) {
            ReservationFilter.State state = errors.collect(parseState(part.trim()), "status");
            if (state != null) {
                states.add(state);
            }
        }
        return states;
    }

    private static ParseResult<ReservationFilter.State> parseState(String token) {
        return switch (token) {
            case "ACTIVE" -> new ParseResult.Valid<>(ReservationFilter.State.ACTIVE);
            case "CANCELLED" -> new ParseResult.Valid<>(ReservationFilter.State.CANCELLED);
            case "EXPIRED" -> new ParseResult.Valid<>(ReservationFilter.State.EXPIRED);
            case "CONVERTED" -> new ParseResult.Valid<>(ReservationFilter.State.CONVERTED);
            default -> new ParseResult.Invalid<>("invalid status '" + token + "'; allowed: " + ALLOWED_STATES);
        };
    }

    private static <T> Optional<T> optional(
            Function<String, String> queryParam,
            String field,
            Function<String, ParseResult<T>> parser,
            FieldErrors errors) {
        String raw = queryParam.apply(field);
        if (raw == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(errors.collect(parser.apply(raw), field));
    }

    private static int limit(String raw, FieldErrors errors) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        try {
            int limit = Integer.parseInt(raw.trim());
            if (limit >= MIN_LIMIT && limit <= MAX_LIMIT) {
                return limit;
            }
        } catch (NumberFormatException _) {
            // Se informa igual que un número fuera de rango.
        }
        errors.add("limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT);
        return DEFAULT_LIMIT;
    }

    private static Optional<String> cursor(String raw, FieldErrors errors) {
        if (raw != null && raw.isBlank()) {
            errors.add("cursor", "must not be blank");
            return Optional.empty();
        }
        return Optional.ofNullable(raw);
    }

    /** Filtros y paginación ya validados. */
    public record ParsedListQuery(ReservationFilter filter, PageRequest page) {}
}
