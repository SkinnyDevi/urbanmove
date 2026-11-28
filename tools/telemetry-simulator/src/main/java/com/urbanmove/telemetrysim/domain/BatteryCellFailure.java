package com.urbanmove.telemetrysim.domain;

import java.util.random.RandomGenerator;

/** Fallo de una celda: la batería cae de golpe entre 40 y 70 puntos. */
public final class BatteryCellFailure implements Anomaly {
    private final double probability;

    public BatteryCellFailure(double probability) {
        if (probability < 0 || probability > 1) {
            throw new IllegalArgumentException("probability must be between 0 and 1");
        }
        this.probability = probability;
    }

    @Override
    public boolean strike(SimulatedVehicle vehicle, RandomGenerator random) {
        if (random.nextDouble() >= probability) {
            return false;
        }
        vehicle.drain(40 + random.nextDouble() * 30);
        return true;
    }
}
