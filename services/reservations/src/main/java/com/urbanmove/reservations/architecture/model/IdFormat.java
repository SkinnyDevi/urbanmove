package com.urbanmove.reservations.architecture.model;

import java.util.regex.Pattern;

/** Formato que debe cumplir el texto de un identificador. */
public record IdFormat(Pattern pattern) {

    public IdFormat(String regex) {
        this(Pattern.compile(regex));
    }

    public ParseResult<String> validate(String raw) {
        if (raw == null || !pattern.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match " + pattern);
        }
        return new ParseResult.Valid<>(raw);
    }
}
