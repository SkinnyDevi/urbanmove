package com.urbanmove.reservations.infrastructure.in.events;

/** Señala un mensaje JSON corrupto o que incumple el contrato AsyncAPI de los eventos consumidos. */
public final class MalformedEventException extends RuntimeException {

    public MalformedEventException(String message) {
        super(message);
    }

    public MalformedEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
