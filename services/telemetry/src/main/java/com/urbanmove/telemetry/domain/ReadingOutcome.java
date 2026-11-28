package com.urbanmove.telemetry.domain;

/** Qué pasó con una lectura al aplicarla a un vehículo. */
public enum ReadingOutcome {
    APPLIED,
    BATTERY_LOW_REPORTED,
    OUT_OF_ORDER,
    INVALID_ODOMETER
}
