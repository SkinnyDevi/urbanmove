package com.urbanmove.incidents.infrastructure.in.scheduling;

import java.time.Duration;

/** Pausa entre dos barridos y tiempo que se da al relé en marcha para terminar al cerrar. */
public record SweepTiming(Duration pause, Duration closingWait) {

    public SweepTiming {
        if (!pause.isPositive() || !closingWait.isPositive()) {
            throw new IllegalArgumentException("pause and closingWait must be > 0");
        }
    }

    public static SweepTiming standard() {
        return new SweepTiming(Duration.ofSeconds(5), Duration.ofSeconds(8));
    }
}
