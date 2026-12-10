package com.urbanmove.datamartsbuilder.architecture.model.state;

import java.time.Instant;

import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Estado auxiliar de reserva para correlacionar RideStarted con la zona y el lead time de reserva. */
public record ReservationRecord(
        String reservationId,
        UserId userId,
        VehicleId vehicleId,
        VehicleType vehicleType,
        ZoneId zoneId,
        Instant reservedAt) {

    public ReservationRecord {
        if (reservationId == null || reservationId.isBlank()) {
            throw new IllegalArgumentException("reservationId must not be blank");
        }
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        if (vehicleId == null) {
            throw new IllegalArgumentException("vehicleId must not be null");
        }
        if (vehicleType == null) {
            throw new IllegalArgumentException("vehicleType must not be null");
        }
        if (zoneId == null) {
            throw new IllegalArgumentException("zoneId must not be null");
        }
        if (reservedAt == null) {
            throw new IllegalArgumentException("reservedAt must not be null");
        }
    }
}
