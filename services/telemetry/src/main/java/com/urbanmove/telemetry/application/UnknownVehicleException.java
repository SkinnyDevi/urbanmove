package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.domain.VehicleId;

/** Llega un evento de un vehículo que telemetry aún no conoce; se reintenta. */
public final class UnknownVehicleException extends RuntimeException {
    public UnknownVehicleException(VehicleId id) {
        super("Unknown vehicle: " + id.value());
    }
}
