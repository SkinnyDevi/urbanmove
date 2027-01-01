package com.urbanmove.rides.architecture.model.ride.pricing;

import java.math.BigDecimal;
import java.time.Duration;

/** Tarifa de desbloqueo más precio por minuto empezado, con importes sin redondear hasta calcular el total. */
public record PerMinuteTariff(BigDecimal unlockFee, BigDecimal pricePerMinute) {

    public PerMinuteTariff {
        if (unlockFee.signum() < 0) {
            throw new IllegalArgumentException("unlockFee must be >= 0");
        }
        if (pricePerMinute.signum() < 0) {
            throw new IllegalArgumentException("pricePerMinute must be >= 0");
        }
    }

    public Money costOf(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("duration must be >= 0");
        }
        long billableMinutes = Math.ceilDiv(duration.toSeconds(), 60L);
        return new Money(unlockFee.add(pricePerMinute.multiply(BigDecimal.valueOf(billableMinutes))));
    }
}
