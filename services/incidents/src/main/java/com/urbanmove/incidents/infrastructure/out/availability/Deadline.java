package com.urbanmove.incidents.infrastructure.out.availability;

import java.time.Duration;

/** Límite de tiempo de una consulta, sobre un reloj que no retrocede. */
record Deadline(long endNanos) {

    static Deadline after(Duration duration) {
        return new Deadline(System.nanoTime() + duration.toNanos());
    }

    Duration remaining() {
        return Duration.ofNanos(endNanos - System.nanoTime());
    }
}
