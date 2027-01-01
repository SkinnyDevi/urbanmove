package com.urbanmove.reservations.architecture.model;

import java.util.function.Function;

/** Resultado sellado del análisis y validación de un valor de dominio. */
public sealed interface ParseResult<T> {

    record Valid<T>(T value) implements ParseResult<T> {}

    record Invalid<T>(String reason) implements ParseResult<T> {}

    default <R> ParseResult<R> map(Function<T, R> mapper) {
        return switch (this) {
            case Valid<T>(T value) -> new Valid<>(mapper.apply(value));
            case Invalid<T>(String reason) -> new Invalid<>(reason);
        };
    }

    default T orThrow(String name) {
        return switch (this) {
            case Valid<T>(T value) -> value;
            case Invalid<T>(String reason) ->
                    throw new IllegalArgumentException("Invalid " + name + ": " + reason);
        };
    }
}
