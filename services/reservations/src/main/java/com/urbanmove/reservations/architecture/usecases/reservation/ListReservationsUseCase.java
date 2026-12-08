package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Caso de uso: listar reservas con control de pertenencia, filtros, cursor opaco y proyección perezosa. */
public final class ListReservationsUseCase implements ListReservations {

    private final ReservationReader reservationReader;
    private final Clock clock;

    public ListReservationsUseCase(ReservationReader reservationReader, Clock clock) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human)) {
            return new Result.Forbidden();
        }
        Optional<UserId> effectiveUserId;
        if (human.hasRole(Role.ADMIN)) {
            effectiveUserId = command.userId();
        } else if (human.hasRole(Role.USER)) {
            if (command.userId().filter(requested -> !requested.equals(human.userId())).isPresent()) {
                return new Result.Forbidden();
            }
            effectiveUserId = Optional.of(human.userId());
        } else {
            return new Result.Forbidden();
        }

        Set<ReservationReader.StateFilter> readerStatuses = mapStatuses(command.statuses());
        ReservationReader.SearchQuery query = new ReservationReader.SearchQuery(
                readerStatuses,
                effectiveUserId,
                command.vehicleId(),
                command.zoneId(),
                command.limit(),
                command.cursor(),
                clock.instant());

        return switch (reservationReader.list(query)) {
            case ReservationReader.ListOutcome.Listed(var page) ->
                    new Result.Listed(new Page(page.items(), page.nextCursor()));
            case ReservationReader.ListOutcome.InvalidCursor ignored -> new Result.InvalidCursor();
        };
    }

    private static Set<ReservationReader.StateFilter> mapStatuses(Set<StateFilter> statuses) {
        if (statuses.isEmpty()) {
            return Set.of();
        }
        EnumSet<ReservationReader.StateFilter> mapped = EnumSet.noneOf(ReservationReader.StateFilter.class);
        for (StateFilter status : statuses) {
            mapped.add(switch (status) {
                case ACTIVE -> ReservationReader.StateFilter.ACTIVE;
                case CANCELLED -> ReservationReader.StateFilter.CANCELLED;
                case EXPIRED -> ReservationReader.StateFilter.EXPIRED;
                case CONVERTED -> ReservationReader.StateFilter.CONVERTED;
            });
        }
        return mapped;
    }
}
