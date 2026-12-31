package com.urbanmove.incidents.architecture.model.parse;

import java.util.function.Function;

/** Motivo en inglés por el que el valor no es válido. */
public record Invalid<T>(String reason) implements ParseResult<T> {

    @Override
    public <R> ParseResult<R> map(Function<T, R> mapper) {
        return new Invalid<>(reason);
    }

    @Override
    public T orThrow(String name) {
        throw new IllegalArgumentException("Invalid " + name + ": " + reason);
    }
}
