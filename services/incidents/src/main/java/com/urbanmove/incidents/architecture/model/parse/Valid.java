package com.urbanmove.incidents.architecture.model.parse;

import java.util.function.Function;

/** Valor que cumple las reglas. */
public record Valid<T>(T value) implements ParseResult<T> {

    @Override
    public <R> ParseResult<R> map(Function<T, R> mapper) {
        return new Valid<>(mapper.apply(value));
    }

    @Override
    public T orThrow(String name) {
        return value;
    }
}
