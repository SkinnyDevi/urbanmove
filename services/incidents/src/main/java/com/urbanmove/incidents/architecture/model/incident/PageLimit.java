package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.ParseResult;

/** Tamaño de página admitido por el contrato (1..200). */
public record PageLimit(int value) {

    private static final int MAX = 200;

    public PageLimit {
        validate(value).orThrow("limit");
    }

    public static ParseResult<PageLimit> parse(int raw) {
        return validate(raw).map(PageLimit::new);
    }

    private static ParseResult<Integer> validate(int raw) {
        if (raw < 1 || raw > MAX) {
            return new ParseResult.Invalid<>("must be between 1 and " + MAX);
        }
        return new ParseResult.Valid<>(raw);
    }
}
