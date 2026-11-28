package com.urbanmove.telemetrysim.application;

import java.time.Duration;
import java.util.Objects;

/** Cuánto tiempo simulado pasa en cada paso y qué parte de la flota circula. */
public record SimulationSettings(Duration simulatedTimePerTick, double ridingShare) {
    public SimulationSettings {
        Objects.requireNonNull(simulatedTimePerTick);
        if (simulatedTimePerTick.isNegative() || simulatedTimePerTick.isZero()) {
            throw new IllegalArgumentException("simulatedTimePerTick must be positive");
        }
        if (ridingShare < 0 || ridingShare > 1) {
            throw new IllegalArgumentException("ridingShare must be between 0 and 1");
        }
    }
}
