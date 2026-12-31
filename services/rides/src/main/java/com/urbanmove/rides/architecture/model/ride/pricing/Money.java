package com.urbanmove.rides.architecture.model.ride.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Importe monetario normalizado a 2 decimales con redondeo HALF_UP y moneda ISO-4217. */
public record Money(BigDecimal amount, String currency) {

    public static final String EUR = "EUR";
    private static final int SCALE = 2;

    public Money {
        if (amount == null) {
            throw new IllegalArgumentException("amount must not be null");
        }
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
        if (currency == null || currency.isBlank()) {
            throw new IllegalArgumentException("currency must not be blank");
        }
        amount = amount.setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static Money eur(BigDecimal amount) {
        return new Money(amount, EUR);
    }
}
