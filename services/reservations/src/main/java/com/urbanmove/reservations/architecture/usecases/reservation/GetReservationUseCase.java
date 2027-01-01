package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: consultar una reserva propia, o cualquiera si es personal, con expiración perezosa sin escritura. */
public final class GetReservationUseCase implements GetReservation {

    private final ReservationReader reader;
    private final Clock clock;

    public GetReservationUseCase(ReservationReader reader, Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human)) {
            return new Result.Forbidden();
        }
        return switch (reader.findById(command.reservationId())) {
            case Lookup.NotFound<Reservation> _ -> new Result.NotFound();
            case Lookup.Found<Reservation>(var reservation) when canView(human, reservation) ->
                    new Result.Found(reservation.projectIfExpired(clock.instant()));
            case Lookup.Found<Reservation> _ -> new Result.Forbidden();
        };
    }

    private static boolean canView(Caller.Human caller, Reservation reservation) {
        return caller.hasRole(Role.ADMIN)
                || caller.hasRole(Role.MAINTENANCE)
                || caller.userId().equals(reservation.userId());
    }
}
