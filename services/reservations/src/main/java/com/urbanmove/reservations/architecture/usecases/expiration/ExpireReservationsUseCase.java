package com.urbanmove.reservations.architecture.usecases.expiration;

import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: barrido acotado de reservas vencidas, con cuarentena de las que tienen los candados rotos. */
public final class ExpireReservationsUseCase implements ExpireReservations {

    private final ExpirationCandidates candidates;
    private final CandidateExpiration expiration;
    private final Clock clock;
    private final SweepBudget budget;

    public ExpireReservationsUseCase(
            ExpirationCandidates candidates,
            ExpirationWriter writer,
            EventDispatcher events,
            Supplier<UUID> eventIds,
            Clock clock,
            SweepBudget budget) {
        this.candidates = Objects.requireNonNull(candidates, "candidates");
        this.expiration = new CandidateExpiration(
                Objects.requireNonNull(writer, "writer"),
                Objects.requireNonNull(events, "events"),
                Objects.requireNonNull(eventIds, "eventIds"));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    @Override
    public Result execute(Command command) {
        if (!command.caller().hasRole(Role.ADMIN)) {
            return new Result.Forbidden();
        }
        ExpirationSweep sweep = new ExpirationSweep(clock.instant(), budget, command.maxBatchSize());
        boolean hasMore = leavesPending(sweep);
        return new Result.Completed(sweep.summary(hasMore, clock.instant()));
    }

    /** Devuelve `true` si paró antes de agotar las vencidas. */
    private boolean leavesPending(ExpirationSweep sweep) {
        Optional<String> token = Optional.empty();
        while (sweep.hasTimeForPage(clock.instant())) {
            var page = candidates.findExpiredActiveCandidates(sweep.startedAt(), sweep.pageLimit(), token);
            if (!examinedAll(page.candidates(), sweep)) {
                return true;
            }
            if (page.nextToken().isEmpty()) {
                return false;
            }
            if (!sweep.canExamineAnother(clock.instant())) {
                return true;
            }
            token = page.nextToken();
        }
        return true;
    }

    private boolean examinedAll(List<ActiveReservation> page, ExpirationSweep sweep) {
        for (ActiveReservation candidate : page) {
            if (!sweep.canExamineAnother(clock.instant())) {
                return false;
            }
            sweep.countExamined();
            if (expiration.expire(candidate, sweep.startedAt())) {
                sweep.countExpired(candidate.reservationId());
            }
        }
        return true;
    }
}
