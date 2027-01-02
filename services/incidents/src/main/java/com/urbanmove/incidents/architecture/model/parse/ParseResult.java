package com.urbanmove.incidents.architecture.model.parse;

import java.util.function.Function;

/** Resultado sellado de validar un valor de dominio. */
public sealed interface ParseResult<T>
        permits Valid, Invalid {

    <R> ParseResult<R> map(Function<T, R> mapper);

    /** Devuelve el valor o lanza la excepción con la que un constructor rechaza un dato inválido. */
    T orThrow(String name);
}
