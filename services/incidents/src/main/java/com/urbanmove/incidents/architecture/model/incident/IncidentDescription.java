package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.parse.ParseResult;

/** Descripción del problema observado por el usuario. */
public record IncidentDescription(String value) {

    private static final TextLimit LIMIT = new TextLimit(1000);

    public IncidentDescription {
        LIMIT.validate(value).orThrow("description");
    }

    public static ParseResult<IncidentDescription> parse(String raw) {
        return LIMIT.validate(raw).map(IncidentDescription::new);
    }
}
