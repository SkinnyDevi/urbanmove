package com.urbanmove.datamartsbuilder.architecture.ports.out;

/** Resultado sellado de una búsqueda por clave en un puerto de lectura. */
public sealed interface Lookup<T> permits Lookup.Found, Lookup.NotFound {

    /** Elemento encontrado para la clave solicitada. */
    record Found<T>(T value) implements Lookup<T> {
    }

    /** Ausencia de elemento para la clave solicitada. */
    record NotFound<T>() implements Lookup<T> {
    }
}
