package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.ParseResult;
import com.urbanmove.incidents.architecture.model.incident.PageLimit;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import java.util.Optional;
import java.util.regex.Pattern;

/** Página pedida en `GET /incidents`; el cursor lo comprueba quien lo emitió. */
record PageQuery(PageRequest page) {

    static final String CURSOR = "cursor";

    private static final PageLimit DEFAULT_LIMIT = new PageLimit(50);
    private static final Pattern INTEGER = Pattern.compile("0|-?[1-9][0-9]{0,8}");

    static Parsed<PageQuery> parse(QueryParameters query) {
        Parsed<Optional<PageLimit>> limit = query.named("limit").optional(PageQuery::parseLimit);
        Parsed<Optional<String>> cursor = query.named(CURSOR).optional(ParseResult.Valid::new);
        if (limit instanceof Parsed.Valid<Optional<PageLimit>>(var validLimit)
                && cursor instanceof Parsed.Valid<Optional<String>>(var validCursor)) {
            return new Parsed.Valid<>(
                    new PageQuery(new PageRequest(validLimit.orElse(DEFAULT_LIMIT), validCursor)));
        }
        return new Parsed.Invalid<>(Parsed.errorsOf(limit, cursor));
    }

    private static ParseResult<PageLimit> parseLimit(String raw) {
        return INTEGER.matcher(raw).matches()
                ? PageLimit.parse(Integer.parseInt(raw))
                : new ParseResult.Invalid<>("must be an integer between 1 and 200");
    }
}
