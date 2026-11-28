package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.domain.VehicleId;

/** El vehículo pedido no tiene telemetría. */
public final class VehicleNotFoundException extends RuntimeException {
    public VehicleNotFoundException(VehicleId id) {
        super("Vehicle not found: " + id.value());
    }
}
