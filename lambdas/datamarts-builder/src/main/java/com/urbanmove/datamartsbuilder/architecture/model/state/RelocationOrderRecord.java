package com.urbanmove.datamartsbuilder.architecture.model.state;

import java.time.Instant;

import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Estado auxiliar de orden de recolocación para unir strategy y quantity al completarse. */
public record RelocationOrderRecord(
        String relocationOrderId,
        ZoneId sourceZoneId,
        ZoneId targetZoneId,
        VehicleType vehicleType,
        RelocationStrategy strategy,
        int quantity,
        Instant createdAt,
        Instant targetCompletionAt) {

    public RelocationOrderRecord {
        if (relocationOrderId == null || relocationOrderId.isBlank()) {
            throw new IllegalArgumentException("relocationOrderId must not be blank");
        }
        if (sourceZoneId == null) {
            throw new IllegalArgumentException("sourceZoneId must not be null");
        }
        if (targetZoneId == null) {
            throw new IllegalArgumentException("targetZoneId must not be null");
        }
        if (vehicleType == null) {
            throw new IllegalArgumentException("vehicleType must not be null");
        }
        if (strategy == null) {
            throw new IllegalArgumentException("strategy must not be null");
        }
        if (quantity < 1) {
            throw new IllegalArgumentException("quantity must be >= 1");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("createdAt must not be null");
        }
        if (targetCompletionAt == null) {
            throw new IllegalArgumentException("targetCompletionAt must not be null");
        }
    }
}
