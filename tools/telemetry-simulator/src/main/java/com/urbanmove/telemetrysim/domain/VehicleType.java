package com.urbanmove.telemetrysim.domain;

/** Tipo de vehículo, con su velocidad media y su consumo de batería. */
public enum VehicleType {
    BIKE(15, 0.6),
    SCOOTER(18, 1.2);

    private final double speedKmh;
    private final double batteryPerKm;

    VehicleType(double speedKmh, double batteryPerKm) {
        this.speedKmh = speedKmh;
        this.batteryPerKm = batteryPerKm;
    }

    public double speedKmh() {
        return speedKmh;
    }

    public double batteryPerKm() {
        return batteryPerKm;
    }
}
