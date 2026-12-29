package com.urbanmove.incidents.architecture.model;

import java.util.function.Function;

/** Resultado sellado de validar un valor de dominio. */
public sealed interface ParseResult<T> {

    <R> ParseResult<R> map(Function<T, R> mapper);

    /** Devuelve el valor o lanza la excepción con la que un constructor rechaza un dato inválido. */
    T orThrow(String name);

    /** Valor que cumple las reglas. */
    record Valid<T>(T value) implements ParseResult<T> {

        @Override
        public <R> ParseResult<R> map(Function<T, R> mapper) {
            return new Valid<>(mapper.apply(value));
        }

        @Override
        public T orThrow(String name) {
            return value;
        }
    }

    /** Motivo en inglés por el que el valor no es válido. */
    record Invalid<T>(String reason) implements ParseResult<T> {

        @Override
        public <R> ParseResult<R> map(Function<T, R> mapper) {
            return new Invalid<>(reason);
        }

        @Override
        public T orThrow(String name) {
            throw new IllegalArgumentException("Invalid " + name + ": " + reason);
        }
    }
}
