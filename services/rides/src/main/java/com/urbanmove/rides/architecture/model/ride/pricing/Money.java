package com.urbanmove.rides.architecture.model.ride.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Importe en euros, redondeado a céntimos (HALF_UP). */
public record Money(BigDecimal amount) {

    private static final int SCALE = 2;

    public Money {
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
        amount = amount.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
