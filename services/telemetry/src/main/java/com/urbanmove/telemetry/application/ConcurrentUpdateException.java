package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.domain.VehicleId;

/** Otra lectura o evento modificó el vehículo entre la lectura y la escritura. */
public final class ConcurrentUpdateException extends RuntimeException {
    public ConcurrentUpdateException(VehicleId id) {
        super("Vehicle " + id.value() + " was modified at the same time");
    }
}
