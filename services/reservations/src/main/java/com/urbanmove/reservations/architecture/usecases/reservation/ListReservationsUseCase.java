package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: listar reservas con filtros y cursor opaco; quien no es `admin` solo ve las suyas. */
public final class ListReservationsUseCase implements ListReservations {

    private final ReservationReader reader;
    private final Clock clock;

    public ListReservationsUseCase(ReservationReader reader, Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human) || !mayList(human, command.filter().userId())) {
            return new Result.Forbidden();
        }
        return switch (reader.list(visibleTo(human, command.filter()), command.page(), clock.instant())) {
            case ReservationReader.ListOutcome.Listed(var page) -> new Result.Listed(page);
            case ReservationReader.ListOutcome.InvalidCursor _ -> new Result.InvalidCursor();
        };
    }

    private static boolean mayList(Caller.Human human, Optional<UserId> requested) {
        return human.hasRole(Role.ADMIN)
                || human.hasRole(Role.USER) && requested.filter(userId -> !userId.equals(human.userId())).isEmpty();
    }

    private static ReservationFilter visibleTo(Caller.Human human, ReservationFilter requested) {
        return human.hasRole(Role.ADMIN) ? requested : requested.withUser(human.userId());
    }
}
