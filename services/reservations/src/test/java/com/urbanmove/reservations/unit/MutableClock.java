package com.urbanmove.reservations.unit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Reloj determinista mutable para tests unitarios de caducidad, ventanas y presupuesto de barrido. */
public final class MutableClock extends Clock {

    private Instant current;

    public MutableClock(Instant initial) {
        this.current = initial;
    }

    public void set(Instant instant) {
        this.current = instant;
    }

    public void advance(Duration duration) {
        this.current = this.current.plus(duration);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return current;
    }
}
