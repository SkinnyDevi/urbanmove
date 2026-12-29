package com.urbanmove.incidents.infrastructure.out.persistence;

import java.time.Duration;

/** Espera entre dos intentos de una transacción. */
@FunctionalInterface
interface RetryPause {

    void sleep(Duration duration);

    static void sleepThread(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry a transaction", interrupted);
        }
    }
}
