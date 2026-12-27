package com.urbanmove.datamartsbuilder.architecture.model;

/** Resultado sellado del análisis y validación de un valor de dominio. */
public sealed interface ParseResult<T> permits ParseResult.Valid, ParseResult.Invalid {

    /** Valor válido obtenido tras superar la validación. */
    record Valid<T>(T value) implements ParseResult<T> {
    }

    /** Error de validación con el motivo en inglés. */
    record Invalid<T>(String reason) implements ParseResult<T> {
    }
}
