package com.urbanmove.incidents.infrastructure.in.scheduling;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

/** Hilo del que un test necesita saber cuándo se queda esperando con un límite de tiempo. */
public record ObservedThread(Thread thread) {

    private static final Duration LIMIT = Duration.ofSeconds(10);

    public void awaitTimedWait() {
        long start = System.nanoTime();
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(System.nanoTime() - start < LIMIT.toNanos(), () -> "Never waited: " + thread.getState());
            Thread.onSpinWait();
        }
    }
}
