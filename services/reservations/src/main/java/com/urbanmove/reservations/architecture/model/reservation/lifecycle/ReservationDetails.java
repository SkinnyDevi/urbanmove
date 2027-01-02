package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.util.UUID;

/** Datos fijados al crear la reserva, comunes a todos sus estados. */
public record ReservationDetails(
        ReservationId reservationId,
        VehicleId vehicleId,
        VehicleType vehicleType,
        UserId userId,
        ZoneId zoneId,
        ReservationWindow window,
        UUID originCorrelationId) {}
