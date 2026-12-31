package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.parse.ParseResult;

/** Motivo por el que se rechaza una incidencia. */
public record RejectionReason(String value) {

    private static final TextLimit LIMIT = new TextLimit(500);

    public RejectionReason {
        LIMIT.validate(value).orThrow("reason");
    }

    public static ParseResult<RejectionReason> parse(String raw) {
        return LIMIT.validate(raw).map(RejectionReason::new);
    }
}
