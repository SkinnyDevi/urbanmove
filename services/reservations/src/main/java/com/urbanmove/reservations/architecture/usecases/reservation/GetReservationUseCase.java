package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: consultar una reserva por identificador con pertenencia y expiración perezosa sin escritura. */
public final class GetReservationUseCase implements GetReservation {

    private final ReservationReader reservationReader;
    private final Clock clock;

    public GetReservationUseCase(ReservationReader reservationReader, Clock clock) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        Caller caller = command.caller();
        boolean privileged = caller.hasRole(Role.ADMIN) || caller.hasRole(Role.MAINTENANCE);
        Optional<UserId> requesterUserId = caller instanceof Caller.Human human && human.hasRole(Role.USER)
                ? Optional.of(human.userId())
                : Optional.empty();
        if (!privileged && requesterUserId.isEmpty()) {
            return new Result.Forbidden();
        }

        return switch (reservationReader.findById(command.reservationId())) {
            case Lookup.NotFound<Reservation> ignored -> new Result.NotFound();
            case Lookup.Found<Reservation>(Reservation reservation) -> {
                if (!privileged && !requesterUserId.map(reservation.userId()::equals).orElse(false)) {
                    yield new Result.Forbidden();
                }
                yield new Result.Found(reservation.projectIfExpired(clock.instant()));
            }
        };
    }
}
