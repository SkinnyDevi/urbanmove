package com.urbanmove.incidents.architecture.ports.out;

/** Resultado sellado de una búsqueda por clave. */
public sealed interface Lookup<T> {

    /** Elemento encontrado. */
    record Found<T>(T value) implements Lookup<T> {
    }

    /** No existe ningún elemento con esa clave. */
    record NotFound<T>() implements Lookup<T> {
    }
}
