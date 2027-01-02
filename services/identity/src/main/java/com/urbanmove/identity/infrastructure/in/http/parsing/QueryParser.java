package com.urbanmove.identity.infrastructure.in.http.parsing;

import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import java.util.Optional;
import java.util.function.Function;

/** Traduce los parámetros de `GET /users`, acumulando todos los errores conforme a RFC 7807. */
public final class QueryParser {

    public static final int DEFAULT_LIMIT = 50;

    private QueryParser() {
    }

    public static ParsedListQuery parseListQuery(Function<String, String> queryParam) {
        FieldErrors errors = new FieldErrors();
        UserFilter filter = new UserFilter(
                optional(queryParam, "role", Role::parse, errors),
                optional(queryParam, "status", QueryParser::parseState, errors));
        PageRequest page = new PageRequest(
                limit(queryParam.apply("limit"), errors),
                cursor(queryParam.apply("cursor"), errors));
        errors.throwIfAny();
        return new ParsedListQuery(filter, page);
    }

    private static <T> Optional<T> optional(
            Function<String, String> queryParam,
            String field,
            Function<String, ParseResult<T>> parser,
            FieldErrors errors) {
        String raw = queryParam.apply(field);
        return raw == null ? Optional.empty() : errors.collect(parser.apply(raw), field);
    }

    private static ParseResult<UserFilter.State> parseState(String raw) {
        return switch (raw) {
            case "ACTIVE" -> new ParseResult.Valid<>(UserFilter.State.ACTIVE);
            case "DELETED" -> new ParseResult.Valid<>(UserFilter.State.DELETED);
            default -> new ParseResult.Invalid<>("must be one of: ACTIVE, DELETED");
        };
    }

    /** Si no es válido devuelve el límite por defecto, para seguir acumulando errores. */
    private static int limit(String raw, FieldErrors errors) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        try {
            int limit = Integer.parseInt(raw.trim());
            if (limit >= PageRequest.MIN_LIMIT && limit <= PageRequest.MAX_LIMIT) {
                return limit;
            }
        } catch (NumberFormatException _) {
            // Se informa igual que un número fuera de rango.
        }
        errors.add(
                "limit", "must be an integer between " + PageRequest.MIN_LIMIT + " and " + PageRequest.MAX_LIMIT);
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
    public record ParsedListQuery(UserFilter filter, PageRequest page) {}
}
