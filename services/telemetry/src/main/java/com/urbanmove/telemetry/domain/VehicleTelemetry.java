package com.urbanmove.telemetry.domain;

import com.urbanmove.telemetry.domain.event.DomainEvent;
import com.urbanmove.telemetry.domain.event.VehicleBatteryLow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Agregado de telemetry: último estado conocido de un vehículo y sus usos desde el último mantenimiento. */
public final class VehicleTelemetry {
    public record Snapshot(VehicleId vehicleId, VehicleType vehicleType, ZoneId zoneId, Integer batteryLevel,
                           Location location, double odometerKm, double odometerAtService, int ridesSinceService,
                           BatteryAlert batteryAlert, Instant lastReadingAt, Instant lastServiceAt, long version) {
    }

    private final VehicleId vehicleId;
    private final VehicleType vehicleType;
    private final long version;
    private final List<DomainEvent> events = new ArrayList<>();
    private ZoneId zoneId;
    private Integer batteryLevel;
    private Location location;
    private double odometerKm;
    private double odometerAtService;
    private int ridesSinceService;
    private BatteryAlert batteryAlert;
    private Instant lastReadingAt;
    private Instant lastServiceAt;

    private VehicleTelemetry(Snapshot s) {
        this.vehicleId = Objects.requireNonNull(s.vehicleId(), "vehicleId");
        this.vehicleType = Objects.requireNonNull(s.vehicleType(), "vehicleType");
        this.zoneId = Objects.requireNonNull(s.zoneId(), "zoneId");
        this.batteryAlert = Objects.requireNonNull(s.batteryAlert(), "batteryAlert");
        this.batteryLevel = s.batteryLevel();
        this.location = s.location();
        this.odometerKm = s.odometerKm();
        this.odometerAtService = s.odometerAtService();
        this.ridesSinceService = s.ridesSinceService();
        this.lastReadingAt = s.lastReadingAt();
        this.lastServiceAt = s.lastServiceAt();
        this.version = s.version();
    }

    public static VehicleTelemetry register(VehicleId id, VehicleType type, ZoneId zone) {
        return new VehicleTelemetry(new Snapshot(id, type, zone, null, null, 0, 0, 0, BatteryAlert.NORMAL,
                null, null, 0));
    }

    public static VehicleTelemetry rehydrate(Snapshot snapshot) {
        return new VehicleTelemetry(snapshot);
    }

    public ReadingOutcome record(Reading reading, BatteryPolicy policy) {
        if (isStale(reading.recordedAt())) {
            return ReadingOutcome.OUT_OF_ORDER;
        }
        if (reading.odometerKm() < odometerKm) {
            return ReadingOutcome.INVALID_ODOMETER;
        }
        batteryLevel = reading.batteryLevel();
        location = reading.location();
        odometerKm = reading.odometerKm();
        lastReadingAt = reading.recordedAt();
        if (batteryAlert == BatteryAlert.LOW_REPORTED && policy.hasRecovered(batteryLevel)) {
            batteryAlert = BatteryAlert.NORMAL;
        }
        if (batteryAlert == BatteryAlert.NORMAL && policy.isLow(batteryLevel)) {
            batteryAlert = BatteryAlert.LOW_REPORTED;
            events.add(new VehicleBatteryLow(vehicleId, vehicleType, batteryLevel, policy.threshold(), zoneId,
                    location, reading.recordedAt()));
            return ReadingOutcome.BATTERY_LOW_REPORTED;
        }
        return ReadingOutcome.APPLIED;
    }

    private boolean isStale(Instant recordedAt) {
        return (lastReadingAt != null && !recordedAt.isAfter(lastReadingAt))
                || (lastServiceAt != null && !recordedAt.isAfter(lastServiceAt));
    }

    public void finishRide(ZoneId destination) {
        zoneId = Objects.requireNonNull(destination, "destination");
        ridesSinceService++;
    }

    public void relocateTo(ZoneId zone) {
        zoneId = Objects.requireNonNull(zone, "zone");
    }

    public void returnToService(ZoneId zone, Instant at) {
        zoneId = Objects.requireNonNull(zone, "zone");
        lastServiceAt = Objects.requireNonNull(at, "at");
        odometerAtService = odometerKm;
        ridesSinceService = 0;
        batteryAlert = BatteryAlert.NORMAL;
    }

    public List<DomainEvent> pullDomainEvents() {
        List<DomainEvent> pulled = List.copyOf(events);
        events.clear();
        return pulled;
    }

    public Snapshot snapshot() {
        return new Snapshot(vehicleId, vehicleType, zoneId, batteryLevel, location, odometerKm, odometerAtService,
                ridesSinceService, batteryAlert, lastReadingAt, lastServiceAt, version);
    }

    public double kmSinceService() {
        return Math.max(0, odometerKm - odometerAtService);
    }

    public VehicleId vehicleId() {
        return vehicleId;
    }

    public long version() {
        return version;
    }
}
