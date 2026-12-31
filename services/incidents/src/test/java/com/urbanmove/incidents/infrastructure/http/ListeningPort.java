package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;

/** Puerto de un servidor del que un test necesita saber cuándo deja de aceptar conexiones. */
public record ListeningPort(int number) {

    private static final Duration LIMIT = Duration.ofSeconds(2);

    public void awaitClosed() {
        long start = System.nanoTime();
        while (accepts()) {
            assertTrue(System.nanoTime() - start < LIMIT.toNanos(), "Still accepting connections");
            Thread.onSpinWait();
        }
    }

    public boolean accepts() {
        try (Socket ignored = new Socket("127.0.0.1", number)) {
            return true;
        } catch (IOException refused) {
            return false;
        }
    }
}
