package com.urbanmove.reservations.architecture.model.vehicle.hold;

import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;

/** Ausencia de apartado activo sobre el vehículo. */
public record EmptyHold(VehicleId vehicleId) implements VehicleHold {}
