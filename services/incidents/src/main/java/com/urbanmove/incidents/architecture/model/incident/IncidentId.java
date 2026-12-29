package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador de una incidencia (`inc-...`). */
public record IncidentId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^inc-[a-z0-9-]+$");

    public IncidentId {
        validate(value).orThrow("incidentId");
    }

    public static ParseResult<IncidentId> parse(String raw) {
        return validate(raw).map(IncidentId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match " + PATTERN);
        }
        return new ParseResult.Valid<>(raw);
    }
}
