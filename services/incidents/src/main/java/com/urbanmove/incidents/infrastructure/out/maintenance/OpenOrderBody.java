package com.urbanmove.incidents.infrastructure.out.maintenance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;

/** Cuerpo `OpenOrderRequest` de `maintenance`, con los nombres de campo de su contrato. */
record OpenOrderBody(String vehicleId, String vehicleType, String reason, String zoneId, String notes) {

    private static final ObjectWriter WRITER = JsonMapper.builder().build().writer();

    static OpenOrderBody of(MaintenanceOrderRequest request) {
        return new OpenOrderBody(
                request.vehicle().vehicleId().value(),
                request.vehicle().type().name(),
                request.reason().name(),
                request.vehicle().zoneId().value(),
                request.notes());
    }

    String toJson() {
        try {
            return WRITER.writeValueAsString(this);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot write the maintenance order request", failure);
        }
    }
}
