package com.urbanmove.telemetry.domain;

/** Umbral de batería baja y margen para volver a avisar cuando se recupera. */
public record BatteryPolicy(int threshold, int rearmMargin) {
    public BatteryPolicy {
        if (threshold < 1 || threshold > 99) {
            throw new IllegalArgumentException("threshold must be between 1 and 99");
        }
        if (rearmMargin < 0) {
            throw new IllegalArgumentException("rearmMargin must not be negative");
        }
    }

    public static BatteryPolicy withThreshold(int threshold) {
        return new BatteryPolicy(threshold, 10);
    }

    boolean isLow(int batteryLevel) {
        return batteryLevel < threshold;
    }

    boolean hasRecovered(int batteryLevel) {
        return batteryLevel >= threshold + rearmMargin;
    }
}
