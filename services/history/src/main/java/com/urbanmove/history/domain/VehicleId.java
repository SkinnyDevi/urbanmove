package com.urbanmove.history.domain;

/** Identificador de vehículo con el formato de los contratos (common.schema.json: ^veh-[a-z0-9-]+$). */
public record VehicleId(String value) {
}
