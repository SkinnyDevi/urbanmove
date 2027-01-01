package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.reservation.InlineExpiration;
import java.time.Instant;
import java.util.Optional;

/** Lee los candados que impiden reservar y caduca los que ya han vencido. */
final class HeldLocks {

    private final ReservationReader reader;
    private final InlineExpiration expiration;

    HeldLocks(ReservationReader reader, InlineExpiration expiration) {
        this.reader = reader;
        this.expiration = expiration;
    }

    /** Si los dos candados son de la misma reserva, basta con caducarla una vez. */
    void expireDue(VehicleId vehicleId, UserId userId, Instant now) {
        Optional<ReservationId> expired = dueOnVehicle(vehicleId, now);
        expired.ifPresent(reservationId -> expiration.expireIfDue(reservationId, now));
        if (reader.findUserHold(userId) instanceof Lookup.Found<ReservationReader.UserHold>(var hold)
                && isDue(hold, now)
                && expired.filter(hold.reservationId()::equals).isEmpty()) {
            expiration.expireIfDue(hold.reservationId(), now);
        }
    }

    Optional<CreateReservation.Result> blockingRide(VehicleId vehicleId, Instant now) {
        // Misma comparación en segundos enteros que la guarda TTL de la transacción.
        return reader.findActiveRide(vehicleId) instanceof Lookup.Found<ReservationReader.ActiveRideMarker>(var ride)
                        && ride.expiresAt().getEpochSecond() >= now.getEpochSecond()
                ? Optional.of(notAvailable(vehicleId, VehicleState.IN_USE))
                : Optional.empty();
    }

    /** Vacío si el apartado del vehículo no existe o había vencido. */
    Optional<CreateReservation.Result> blockingVehicleHold(VehicleId vehicleId, Instant now) {
        if (!(reader.findVehicleHold(vehicleId) instanceof ActiveHold hold)) {
            return Optional.empty();
        }
        if (hold.isExpiredAt(now)) {
            expiration.expireIfDue(hold.reservationId(), now);
            return Optional.empty();
        }
        return Optional.of(notAvailable(vehicleId, VehicleState.RESERVED));
    }

    /** Vacío si el usuario no tiene otra reserva o si había vencido. */
    Optional<CreateReservation.Result> blockingUserHold(UserId userId, Instant now) {
        if (!(reader.findUserHold(userId) instanceof Lookup.Found<ReservationReader.UserHold>(var hold))) {
            return Optional.empty();
        }
        if (isDue(hold, now)) {
            expiration.expireIfDue(hold.reservationId(), now);
            return Optional.empty();
        }
        return Optional.of(
                new CreateReservation.Result.ActiveReservationExists(userId, Optional.of(hold.reservationId())));
    }

    static CreateReservation.Result notAvailable(VehicleId vehicleId, VehicleState state) {
        return new CreateReservation.Result.VehicleNotAvailable(vehicleId, Optional.of(state));
    }

    private Optional<ReservationId> dueOnVehicle(VehicleId vehicleId, Instant now) {
        return reader.findVehicleHold(vehicleId) instanceof ActiveHold hold && hold.isExpiredAt(now)
                ? Optional.of(hold.reservationId())
                : Optional.empty();
    }

    private static boolean isDue(ReservationReader.UserHold hold, Instant now) {
        return !now.isBefore(hold.expiresAt());
    }
}
