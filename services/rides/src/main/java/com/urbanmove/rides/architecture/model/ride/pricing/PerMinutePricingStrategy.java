package com.urbanmove.rides.architecture.model.ride.pricing;

import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.math.BigDecimal;
import java.time.Duration;

/** Tarificación por minutos con una tarifa por cada tipo de vehículo. */
public record PerMinutePricingStrategy(PerMinuteTariff bike, PerMinuteTariff scooter)
        implements RidePricingStrategy {

    private static final PerMinuteTariff STANDARD_BIKE =
            new PerMinuteTariff(new BigDecimal("0.50"), new BigDecimal("0.10"));

    private static final PerMinuteTariff STANDARD_SCOOTER =
            new PerMinuteTariff(new BigDecimal("1.00"), new BigDecimal("0.17"));

    public static PerMinutePricingStrategy standard() {
        return new PerMinutePricingStrategy(STANDARD_BIKE, STANDARD_SCOOTER);
    }

    @Override
    public Money calculate(VehicleType vehicleType, Duration duration) {
        return switch (vehicleType) {
            case BIKE -> bike.costOf(duration);
            case SCOOTER -> scooter.costOf(duration);
        };
    }
}
