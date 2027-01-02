package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Reserva por crear: todo menos su ventana, que empieza en cada intento de guardarla. */
record ReservationDraft(
        ReservationId reservationId,
        VehicleId vehicleId,
        VehicleType vehicleType,
        UserId userId,
        ZoneId zoneId,
        UUID correlationId) {

    ReservationDetails startingAt(Instant now, Duration ttl) {
        return new ReservationDetails(
                reservationId,
                vehicleId,
                vehicleType,
                userId,
                zoneId,
                ReservationWindow.startingAt(now, ttl),
                correlationId);
    }
}
