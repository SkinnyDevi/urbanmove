package com.urbanmove.incidents.architecture.usecases;

import java.util.Optional;
import java.util.function.Supplier;

/** Repite una escritura optimista mientras otra escritura se le adelante. */
public final class OptimisticWrites {

    private static final int MAX_WRITES = 5;

    private OptimisticWrites() {}

    /** `attempt` devuelve vacío cuando hay que releer y reintentar; `onExhausted`, lo que queda al agotarlos. */
    public static <T> T retry(Supplier<Optional<T>> attempt, Supplier<T> onExhausted) {
        for (int write = 1; write <= MAX_WRITES; write++) {
            Optional<T> result = attempt.get();
            if (result.isPresent()) {
                return result.get();
            }
        }
        return onExhausted.get();
    }
}
