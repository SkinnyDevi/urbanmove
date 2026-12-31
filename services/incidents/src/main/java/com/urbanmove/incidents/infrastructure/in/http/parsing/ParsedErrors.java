package com.urbanmove.incidents.infrastructure.in.http.parsing;

import java.util.List;
import java.util.function.Function;

/** Dato que no lo cumple. */
public record ParsedErrors<T>(List<FieldError> errors) implements Parsed<T> {

    @Override
    public <R> Parsed<R> then(Function<T, Parsed<R>> next) {
        return new ParsedErrors<>(errors);
    }
}
