package com.urbanmove.reservations.architecture.usecases.expiration;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Caso de uso: barrido acotado por lotes de reservas vencidas con tres cotas de parada,
 * reserva por peor caso por operación y cuarentena de invariantes rotas.
 */
public final class ExpireReservationsUseCase implements ExpireReservations {

    public static final Duration DEFAULT_TIME_BUDGET = Duration.ofMillis(2_500);
    public static final Duration DEFAULT_WORST_CASE_PER_PAGE = Duration.ofMillis(400);
    public static final Duration DEFAULT_WORST_CASE_PER_CANDIDATE = Duration.ofMillis(800);
    public static final int CANDIDATE_MULTIPLIER = 3;

    private final ReservationReader reservationReader;
    private final ReservationWriter reservationWriter;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;
    private final Duration timeBudget;
    private final Duration worstCasePerPage;
    private final Duration worstCasePerCandidate;

    public ExpireReservationsUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this(
                reservationReader,
                reservationWriter,
                eventDispatcher,
                eventIdGenerator,
                clock,
                DEFAULT_TIME_BUDGET,
                DEFAULT_WORST_CASE_PER_PAGE,
                DEFAULT_WORST_CASE_PER_CANDIDATE);
    }

    public ExpireReservationsUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock,
            Duration timeBudget) {
        this(
                reservationReader,
                reservationWriter,
                eventDispatcher,
                eventIdGenerator,
                clock,
                timeBudget,
                DEFAULT_WORST_CASE_PER_PAGE,
                DEFAULT_WORST_CASE_PER_CANDIDATE);
    }

    public ExpireReservationsUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock,
            Duration timeBudget,
            Duration worstCasePerPage,
            Duration worstCasePerCandidate) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timeBudget = Objects.requireNonNull(timeBudget, "timeBudget");
        this.worstCasePerPage = Objects.requireNonNull(worstCasePerPage, "worstCasePerPage");
        this.worstCasePerCandidate = Objects.requireNonNull(worstCasePerCandidate, "worstCasePerCandidate");
        if (timeBudget.isNegative() || timeBudget.isZero()) {
            throw new IllegalArgumentException("timeBudget must be positive");
        }
        if (worstCasePerPage.isNegative()) {
            throw new IllegalArgumentException("worstCasePerPage must be >= 0");
        }
        if (worstCasePerCandidate.isNegative()) {
            throw new IllegalArgumentException("worstCasePerCandidate must be >= 0");
        }
        if (timeBudget.compareTo(worstCasePerPage) <= 0) {
            throw new IllegalArgumentException("timeBudget must exceed worstCasePerPage");
        }
        if (timeBudget.compareTo(worstCasePerCandidate) <= 0) {
            throw new IllegalArgumentException("timeBudget must exceed worstCasePerCandidate");
        }
    }

    @Override
    public Result execute(Command command) {
        if (!command.caller().hasRole(Role.ADMIN)) {
            return new Result.Forbidden();
        }

        int maxBatchSize = command.maxBatchSize();
        int maxCandidates = maxBatchSize * CANDIDATE_MULTIPLIER;
        Instant sweepStartedAt = clock.instant();
        Instant deadline = sweepStartedAt.plus(timeBudget);
        Instant candidateCutoff = deadline.minus(worstCasePerCandidate);
        Instant pageCutoff = deadline.minus(worstCasePerPage);
        int pageLimit = Math.min(maxBatchSize + 1, 200);

        List<ReservationId> expiredIds = new ArrayList<>();
        int examined = 0;
        boolean hasMore = false;
        Optional<String> token = Optional.empty();

        while (true) {
            if (!clock.instant().isBefore(pageCutoff)) {
                hasMore = true;
                break;
            }
            ReservationReader.ExpirationCandidatePage page =
                    reservationReader.findExpiredActiveCandidates(sweepStartedAt, pageLimit, token);
            List<Reservation.Active> candidates = page.candidates();

            boolean stoppedEarly = false;
            for (int i = 0; i < candidates.size(); i++) {
                if (expiredIds.size() >= maxBatchSize
                        || examined >= maxCandidates
                        || !clock.instant().isBefore(candidateCutoff)) {
                    hasMore = true;
                    stoppedEarly = true;
                    break;
                }
                examined++;
                Reservation.Active candidate = candidates.get(i);
                if (!candidate.isExpiredAt(sweepStartedAt)) {
                    continue;
                }
                if (candidate.expire(sweepStartedAt)
                        instanceof TransitionResult.Transitioned<
                                Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var transitioned)) {
                    List<EventDispatcher.OutgoingEvent> outgoing = transitioned.events().stream()
                            .map(event -> new EventDispatcher.OutgoingEvent(
                                    eventIdGenerator.get(), candidate.originCorrelationId(), event))
                            .toList();
                    switch (reservationWriter.expireForSweep(
                            transitioned.reservation(), candidate.version(), outgoing)) {
                        case ReservationWriter.ExpireOutcome.Expired ignored -> {
                            eventDispatcher.dispatchBestEffort(outgoing);
                            expiredIds.add(candidate.reservationId());
                        }
                        case ReservationWriter.ExpireOutcome.AlreadyClosedOrModified ignored -> {
                            // Omitido sin error; ya cerrado o modificado concurrentemente.
                        }
                        case ReservationWriter.ExpireOutcome.ConcurrentConflict ignored -> {
                            // Omitido sin reintentar en el escritor; el siguiente tick lo absorberá.
                        }
                        case ReservationWriter.ExpireOutcome.BrokenHoldInvariant ignored -> {
                            // Mueve el candidato a gsi1pk = BROKEN_HOLDS para desatascar la cabeza de gsi1.
                            reservationWriter.quarantineBrokenHold(candidate);
                        }
                    }
                }
            }

            if (stoppedEarly) {
                break;
            }
            if (page.nextToken().isEmpty()) {
                hasMore = false;
                break;
            }
            if (expiredIds.size() >= maxBatchSize
                    || examined >= maxCandidates
                    || !clock.instant().isBefore(pageCutoff)
                    || !clock.instant().isBefore(candidateCutoff)) {
                hasMore = true;
                break;
            }
            token = page.nextToken();
        }

        BatchSummary summary = new BatchSummary(expiredIds.size(), expiredIds, hasMore, clock.instant());
        return new Result.Completed(summary);
    }
}
