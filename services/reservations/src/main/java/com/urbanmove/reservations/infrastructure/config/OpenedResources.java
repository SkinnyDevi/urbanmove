package com.urbanmove.reservations.infrastructure.config;

import java.util.ArrayDeque;
import java.util.Deque;

/** Recursos abiertos hasta ahora; se cierran en orden inverso, también si el arranque falla a medias. */
final class OpenedResources implements AutoCloseable {

    private final Deque<AutoCloseable> opened = new ArrayDeque<>();

    <T extends AutoCloseable> T register(T resource) {
        opened.push(resource);
        return resource;
    }

    /** El fallo al cerrar uno no impide cerrar los demás. */
    @Override
    public void close() {
        while (!opened.isEmpty()) {
            try {
                opened.pop().close();
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            } catch (Exception _) {
                // Se sigue con el siguiente.
            }
        }
    }
}
