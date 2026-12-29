package com.urbanmove.incidents.architecture.model.vehicle;

/** Vehículo afectado, con el tipo y la zona que tenía al reportar la incidencia. */
public record ReportedVehicle(VehicleId vehicleId, VehicleType type, ZoneId zoneId) {
}
