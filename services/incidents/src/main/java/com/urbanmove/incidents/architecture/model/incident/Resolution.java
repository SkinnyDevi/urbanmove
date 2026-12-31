package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.parse.ParseResult;

/** Resumen de la solución aplicada. */
public record Resolution(String value) {

    private static final TextLimit LIMIT = new TextLimit(1000);

    public Resolution {
        LIMIT.validate(value).orThrow("resolution");
    }

    public static ParseResult<Resolution> parse(String raw) {
        return LIMIT.validate(raw).map(Resolution::new);
    }
}
