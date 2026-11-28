package com.urbanmove.telemetry.domain.event;

import com.urbanmove.telemetry.domain.Location;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleType;
import com.urbanmove.telemetry.domain.ZoneId;
import java.time.Instant;
import java.util.Objects;

/** La batería del vehículo ha bajado del umbral. */
public record VehicleBatteryLow(VehicleId vehicleId, VehicleType vehicleType, int batteryLevel, int threshold,
                                ZoneId zoneId, Location location, Instant occurredAt) implements DomainEvent {
    public VehicleBatteryLow {
        Objects.requireNonNull(vehicleId);
        Objects.requireNonNull(vehicleType);
        Objects.requireNonNull(zoneId);
        Objects.requireNonNull(occurredAt);
    }

    @Override
    public String eventType() {
        return "VehicleBatteryLow";
    }
}
