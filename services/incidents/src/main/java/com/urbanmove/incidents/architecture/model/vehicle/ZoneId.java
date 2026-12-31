package com.urbanmove.incidents.architecture.model.vehicle;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.regex.Pattern;

/** Identificador de una zona de la ciudad. */
public record ZoneId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^[a-z0-9-]+$");

    public ZoneId {
        validate(value).orThrow("zoneId");
    }

    public static ParseResult<ZoneId> parse(String raw) {
        return validate(raw).map(ZoneId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new Invalid<>("must match " + PATTERN);
        }
        return new Valid<>(raw);
    }
}
