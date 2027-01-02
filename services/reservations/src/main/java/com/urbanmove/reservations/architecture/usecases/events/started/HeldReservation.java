package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;

/** Reserva `ACTIVE` a la que apunta un candado, con el usuario y el vehículo que figuran en él. */
public record HeldReservation(UserId userId, VehicleId vehicleId, ActiveReservation reservation) {}
