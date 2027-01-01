package com.urbanmove.reservations.architecture.ports.out.persistence;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import java.time.Instant;

/** Puerto de salida de lectura de reservas, candados y marcadores de viaje. */
public interface ReservationReader {

    Lookup<Reservation> findById(ReservationId reservationId);

    VehicleHold findVehicleHold(VehicleId vehicleId);

    Lookup<UserHold> findUserHold(UserId userId);

    Lookup<ActiveRideMarker> findActiveRide(VehicleId vehicleId);

    Lookup<EndedRideTombstone> findEndedRide(RideId rideId);

    /** Las reservas ya vencidas en `now` se filtran y devuelven como `EXPIRED`, aunque sigan guardadas como `ACTIVE`. */
    ListOutcome list(ReservationFilter filter, PageRequest page, Instant now);

    /** Candado de unicidad activo del usuario (`USER#<userId>#HOLD`). */
    record UserHold(UserId userId, ReservationId reservationId, VehicleId vehicleId, Instant expiresAt) {}

    /** Marcador de viaje en curso sobre un vehículo (`VEHICLE#<vehicleId>#RIDE`). */
    record ActiveRideMarker(
            VehicleId vehicleId, RideId rideId, UserId userId, Instant startedAt, Instant expiresAt) {}

    /** Lápida de viaje ya finalizado (`RIDE_ENDED#<rideId>`). */
    record EndedRideTombstone(RideId rideId, VehicleId vehicleId, Instant finishedAt) {}

    /** Resultado sellado de una consulta de listado paginado. */
    sealed interface ListOutcome {

        record Listed(ListReservations.Page page) implements ListOutcome {}

        record InvalidCursor() implements ListOutcome {}
    }
}
