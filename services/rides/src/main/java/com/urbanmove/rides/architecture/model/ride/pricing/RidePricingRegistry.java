package com.urbanmove.rides.architecture.model.ride.pricing;

import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Registro de estrategias de tarificación indexado por `VehicleType` (extensible sin modificar casos de uso, OCP). */
public final class RidePricingRegistry {

    private final Map<VehicleType, RidePricingStrategy> strategies;

    public RidePricingRegistry(List<RidePricingStrategy> strategies) {
        if (strategies == null || strategies.isEmpty()) {
            throw new IllegalArgumentException("At least one pricing strategy is required");
        }
        EnumMap<VehicleType, RidePricingStrategy> map = new EnumMap<>(VehicleType.class);
        strategies.forEach(strategy -> register(map, strategy));
        this.strategies = Map.copyOf(map);
    }

    public static RidePricingRegistry defaultRegistry() {
        return new RidePricingRegistry(List.of(
                PerMinutePricingStrategy.bike(), PerMinutePricingStrategy.scooter()));
    }

    public RidePricingStrategy forType(VehicleType vehicleType) {
        RidePricingStrategy strategy = strategies.get(vehicleType);
        if (strategy == null) {
            throw new IllegalStateException("No pricing strategy registered for " + vehicleType);
        }
        return strategy;
    }

    private static void register(Map<VehicleType, RidePricingStrategy> map, RidePricingStrategy strategy) {
        if (strategy == null) {
            throw new IllegalArgumentException("Pricing strategy must not be null");
        }
        if (map.put(strategy.vehicleType(), strategy) != null) {
            throw new IllegalArgumentException("Duplicate pricing strategy for " + strategy.vehicleType());
        }
    }
}
