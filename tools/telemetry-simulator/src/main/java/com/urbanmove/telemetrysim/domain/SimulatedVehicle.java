package com.urbanmove.telemetrysim.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Un vehículo simulado: circula dentro de su zona, gasta batería, suma kilómetros y sigue lo que sabe telemetry. */
public final class SimulatedVehicle {
    private static final double IDLE_DRAIN_PER_HOUR = 0.2;

    private final String vehicleId;
    private final VehicleType type;
    private ZoneArea zone;
    private Location location;
    private double battery;
    private double odometerKm;
    private Instant lastServiceSeen;

    public SimulatedVehicle(String vehicleId, VehicleType type, ZoneArea zone, Location location, double battery,
                            double odometerKm) {
        this.vehicleId = Objects.requireNonNull(vehicleId);
        this.type = Objects.requireNonNull(type);
        this.zone = Objects.requireNonNull(zone);
        this.location = Objects.requireNonNull(location);
        this.battery = clamp(battery);
        this.odometerKm = odometerKm;
    }

    public void ride(Duration time, RandomGenerator random) {
        if (battery <= 0) {
            idle(time);
            return;
        }
        double km = type.speedKmh() * time.toSeconds() / 3600.0;
        double angle = random.nextDouble() * 2 * Math.PI;
        Location next = location.offset(km * 1000 * Math.cos(angle) / 4, km * 1000 * Math.sin(angle) / 4);
        location = zone.contains(next) ? next : zone.randomPoint(random);
        odometerKm += km;
        battery = clamp(battery - km * type.batteryPerKm());
    }

    public void idle(Duration time) {
        battery = clamp(battery - IDLE_DRAIN_PER_HOUR * time.toSeconds() / 3600.0);
    }

    public void drain(double points) {
        battery = clamp(battery - points);
    }

    public void resume(ObservedVehicle observed, ZoneArea observedZone, RandomGenerator random) {
        moveTo(observedZone, observed.location(), random);
        odometerKm = Math.max(odometerKm, observed.odometerKm());
        if (observed.servicedAfterLastReading()) {
            battery = 100;
        } else if (observed.batteryLevel() != null) {
            battery = clamp(observed.batteryLevel());
        }
        lastServiceSeen = observed.lastServiceAt();
    }

    public boolean follow(ObservedVehicle observed, ZoneArea observedZone, RandomGenerator random) {
        if (!observedZone.zoneId().equals(zone.zoneId())) {
            moveTo(observedZone, null, random);
        }
        Instant serviceAt = observed.lastServiceAt();
        if (serviceAt == null || (lastServiceSeen != null && !serviceAt.isAfter(lastServiceSeen))) {
            return false;
        }
        lastServiceSeen = serviceAt;
        battery = 100;
        return true;
    }

    public Reading read(Instant at) {
        return new Reading(vehicleId, at, (int) Math.floor(battery), location, Math.ceil(odometerKm * 1000) / 1000.0);
    }

    public String vehicleId() {
        return vehicleId;
    }

    public String zoneId() {
        return zone.zoneId();
    }

    public double battery() {
        return battery;
    }

    private void moveTo(ZoneArea newZone, Location known, RandomGenerator random) {
        zone = Objects.requireNonNull(newZone);
        location = known != null && newZone.contains(known) ? known : newZone.randomPoint(random);
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(100, value));
    }
}
