package com.urbanmove.identity.architecture.ports.out;

/** Resultado sellado de una búsqueda por clave en un puerto de lectura. */
public sealed interface Lookup<T> {

    record Found<T>(T value) implements Lookup<T> {}

    record NotFound<T>() implements Lookup<T> {}
}
