package com.urbanmove.rides.architecture.model.ride.pricing;

import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.time.Duration;

/** Estrategia de cálculo del coste preliminar según el tipo de vehículo y la duración (patrón Strategy, D6). */
@FunctionalInterface
public interface RidePricingStrategy {

    Money calculate(VehicleType vehicleType, Duration duration);
}
