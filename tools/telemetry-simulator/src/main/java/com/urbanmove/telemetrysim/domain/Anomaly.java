package com.urbanmove.telemetrysim.domain;

import java.util.random.RandomGenerator;

/** Patrón Strategy: un fallo que puede ocurrirle a un vehículo en un paso de la simulación. */
public interface Anomaly {
    boolean strike(SimulatedVehicle vehicle, RandomGenerator random);
}
