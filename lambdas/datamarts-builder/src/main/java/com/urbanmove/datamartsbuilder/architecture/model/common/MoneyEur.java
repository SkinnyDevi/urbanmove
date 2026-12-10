package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Importe monetario en EUR no negativo. */
public record MoneyEur(BigDecimal amount) {

    public static final MoneyEur ZERO = new MoneyEur(BigDecimal.ZERO);

    public MoneyEur {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }

        amount = amount.setScale(2, RoundingMode.HALF_UP);
    }

    public String currency() {
        return "EUR";
    }

    public MoneyEur add(MoneyEur other) {
        if (other == null) {
            throw new IllegalArgumentException("other money must not be null");
        }

        return new MoneyEur(amount.add(other.amount));
    }

    public static ParseResult<MoneyEur> parse(BigDecimal raw) {
        if (raw == null || raw.compareTo(BigDecimal.ZERO) < 0) {
            return new ParseResult.Invalid<>("amount must be >= 0");
        }
		
        return new ParseResult.Valid<>(new MoneyEur(raw));
    }
}
