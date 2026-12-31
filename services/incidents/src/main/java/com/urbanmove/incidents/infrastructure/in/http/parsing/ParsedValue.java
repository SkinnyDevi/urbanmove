package com.urbanmove.incidents.infrastructure.in.http.parsing;

import java.util.List;
import java.util.function.Function;

/** Dato que cumple el contrato. */
public record ParsedValue<T>(T value) implements Parsed<T> {

    @Override
    public List<FieldError> errors() {
        return List.of();
    }

    @Override
    public <R> Parsed<R> then(Function<T, Parsed<R>> next) {
        return next.apply(value);
    }
}
