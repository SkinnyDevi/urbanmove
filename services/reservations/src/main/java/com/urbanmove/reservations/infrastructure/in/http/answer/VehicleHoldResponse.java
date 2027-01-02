package com.urbanmove.reservations.infrastructure.in.http.answer;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;

/** DTO JSON de salida del apartado de un vehículo alineado con `VehicleHold` de `reservations.yaml`. */
public record VehicleHoldResponse(
        String vehicleId,
        boolean held,
        boolean heldByRequester,
        String reservationId,
        String expiresAt) {

    public static VehicleHoldResponse from(GetVehicleHold.HoldView view) {
        return new VehicleHoldResponse(
                view.vehicleId().value(),
                view.held(),
                view.heldByRequester(),
                view.reservationId().map(ReservationId::value).orElse(null),
                view.expiresAt().map(ReservationResponse::formatInstant).orElse(null));
    }
}
