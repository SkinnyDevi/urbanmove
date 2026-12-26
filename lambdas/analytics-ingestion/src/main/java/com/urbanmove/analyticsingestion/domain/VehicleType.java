package com.urbanmove.analyticsingestion.domain;

import java.util.Optional;

/** Tipo de vehículo de la flota (common.schema.json#/$defs/vehicleType). */
public enum VehicleType {
	BIKE,
	SCOOTER;

	public static Optional<VehicleType> fromNullable(String value) {
		if (value == null || value.isBlank())
			return Optional.empty();

		try {
			return Optional.of(VehicleType.valueOf(value));
		} catch (IllegalArgumentException exception) {
			throw new IllegalArgumentException("Invalid vehicleType: " + value, exception);
		}
	}
}
