package com.urbanmove.datamartsbuilder.architecture.model;

/** Resultado sellado de una transición en la máquina de estados del agregado. */
public sealed interface TransitionResult<T, A>
        permits TransitionResult.Transitioned, TransitionResult.Rejected {

    /** Transición aceptada con el nuevo estado del agregado. */
    record Transitioned<T, A>(T value) implements TransitionResult<T, A> {
    }

    /** Transición rechazada con la acción intentada y el motivo. */
    record Rejected<T, A>(A action, String reason) implements TransitionResult<T, A> {
    }
}
