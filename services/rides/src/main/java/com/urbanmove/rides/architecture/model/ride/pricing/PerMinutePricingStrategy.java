package com.urbanmove.rides.architecture.model.ride.pricing;

import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.math.BigDecimal;

/** Tarifa de desbloqueo más coste por minuto redondeado hacia arriba (`ceil`), en EUR con 2 decimales HALF_UP. */
public record PerMinutePricingStrategy(
        VehicleType vehicleType, BigDecimal unlockFee, BigDecimal perMinuteRate) implements RidePricingStrategy {

    public PerMinutePricingStrategy {
        if (vehicleType == null) {
            throw new IllegalArgumentException("vehicleType must not be null");
        }
        if (unlockFee == null || unlockFee.signum() < 0) {
            throw new IllegalArgumentException("unlockFee must be >= 0");
        }
        if (perMinuteRate == null || perMinuteRate.signum() < 0) {
            throw new IllegalArgumentException("perMinuteRate must be >= 0");
        }
    }

    public static PerMinutePricingStrategy bike() {
        return new PerMinutePricingStrategy(
                VehicleType.BIKE, new BigDecimal("0.50"), new BigDecimal("0.10"));
    }

    public static PerMinutePricingStrategy scooter() {
        return new PerMinutePricingStrategy(
                VehicleType.SCOOTER, new BigDecimal("1.00"), new BigDecimal("0.17"));
    }

    @Override
    public Money calculate(long durationSeconds) {
        if (durationSeconds < 0L) {
            throw new IllegalArgumentException("durationSeconds must be >= 0");
        }
        long billableMinutes = durationSeconds == 0L ? 0L : (durationSeconds + 59L) / 60L;
        BigDecimal total = unlockFee.add(perMinuteRate.multiply(BigDecimal.valueOf(billableMinutes)));
        return Money.eur(total);
    }
}
