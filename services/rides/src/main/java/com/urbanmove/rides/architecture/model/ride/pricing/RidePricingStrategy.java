package com.urbanmove.rides.architecture.model.ride.pricing;

import com.urbanmove.rides.architecture.model.vehicle.VehicleType;

/** Estrategia de cálculo del coste preliminar de un viaje por tipo de vehículo (patrón Strategy, D6). */
public interface RidePricingStrategy {

    VehicleType vehicleType();

    Money calculate(long durationSeconds);
}
