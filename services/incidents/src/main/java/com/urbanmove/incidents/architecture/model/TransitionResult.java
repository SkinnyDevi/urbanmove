package com.urbanmove.incidents.architecture.model;

/** Resultado sellado de una transición: el nuevo estado o el rechazo tipado. */
public sealed interface TransitionResult<T, R> {

    /** Transición aplicada. */
    record Transitioned<T, R>(T value) implements TransitionResult<T, R> {
    }

    /** Transición ilegal en el estado actual. */
    record Rejected<T, R>(R rejection) implements TransitionResult<T, R> {
    }
}
