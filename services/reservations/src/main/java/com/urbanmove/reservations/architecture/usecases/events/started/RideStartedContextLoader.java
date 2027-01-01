package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Lee de una vez lo que necesitan las reglas, sin repetir la lectura de una misma reserva. */
final class RideStartedContextLoader {

    private final ReservationReader reader;

    RideStartedContextLoader(ReservationReader reader) {
        this.reader = reader;
    }

    RideStartedContext load(ApplyRideStarted.Command command, Instant now, boolean markerWritable) {
        Map<ReservationId, Lookup<Reservation>> alreadyRead = new HashMap<>();
        Function<ReservationId, Lookup<Reservation>> reservations =
                reservationId -> alreadyRead.computeIfAbsent(reservationId, reader::findById);
        RideMarkers markers = new RideMarkers(
                markerWritable, reader.findEndedRide(command.rideId()), reader.findActiveRide(command.vehicleId()));
        VehicleHold vehicleHold = reader.findVehicleHold(command.vehicleId());
        return new RideStartedContext(
                command,
                now,
                markers,
                vehicleHold,
                heldBy(vehicleHold, reservations),
                heldBy(reader.findUserHold(command.userId()), reservations),
                command.reservationId().map(reservations).orElseGet(Lookup.NotFound::new));
    }

    private static Optional<HeldReservation> heldBy(
            VehicleHold hold, Function<ReservationId, Lookup<Reservation>> reservations) {
        return hold instanceof ActiveHold active
                ? held(active.userId(), active.vehicleId(), reservations.apply(active.reservationId()))
                : Optional.empty();
    }

    private static Optional<HeldReservation> heldBy(
            Lookup<ReservationReader.UserHold> hold, Function<ReservationId, Lookup<Reservation>> reservations) {
        return hold instanceof Lookup.Found<ReservationReader.UserHold>(var active)
                ? held(active.userId(), active.vehicleId(), reservations.apply(active.reservationId()))
                : Optional.empty();
    }

    private static Optional<HeldReservation> held(
            UserId userId, VehicleId vehicleId, Lookup<Reservation> reservation) {
        return reservation instanceof Lookup.Found<Reservation>(ActiveReservation active)
                ? Optional.of(new HeldReservation(userId, vehicleId, active))
                : Optional.empty();
    }
}
