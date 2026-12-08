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

/** Caso de uso: barrido acotado por lotes de reservas vencidas con tres cotas de parada y outbox. */
public final class ExpireReservationsUseCase implements ExpireReservations {

    public static final Duration DEFAULT_TIME_BUDGET = Duration.ofSeconds(2);
    public static final int CANDIDATE_MULTIPLIER = 3;

    private final ReservationReader reservationReader;
    private final ReservationWriter reservationWriter;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;
    private final Duration timeBudget;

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
                DEFAULT_TIME_BUDGET);
    }

    public ExpireReservationsUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock,
            Duration timeBudget) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timeBudget = Objects.requireNonNull(timeBudget, "timeBudget");
        if (timeBudget.isNegative() || timeBudget.isZero()) {
            throw new IllegalArgumentException("timeBudget must be positive");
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
        int pageLimit = Math.min(maxBatchSize + 1, 200);

        List<ReservationId> expiredIds = new ArrayList<>();
        int examined = 0;
        boolean hasMore = false;
        Optional<String> token = Optional.empty();

        while (true) {
            ReservationReader.ExpirationCandidatePage page =
                    reservationReader.findExpiredActiveCandidates(sweepStartedAt, pageLimit, token);
            List<Reservation.Active> candidates = page.candidates();

            boolean stoppedEarly = false;
            for (int i = 0; i < candidates.size(); i++) {
                if (expiredIds.size() >= maxBatchSize
                        || examined >= maxCandidates
                        || !clock.instant().isBefore(deadline)) {
                    hasMore = true;
                    stoppedEarly = true;
                    break;
                }
                examined++;
                Reservation.Active candidate = candidates.get(i);
                if (!candidate.isExpiredAt(sweepStartedAt)) {
                    continue;
                }
                if (candidate.expire()
                        instanceof TransitionResult.Transitioned<
                                Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var transitioned)) {
                    List<EventDispatcher.OutgoingEvent> outgoing = transitioned.events().stream()
                            .map(event -> new EventDispatcher.OutgoingEvent(
                                    eventIdGenerator.get(), candidate.originCorrelationId(), event))
                            .toList();
                    switch (reservationWriter.expire(transitioned.reservation(), candidate.version(), outgoing)) {
                        case ReservationWriter.ExpireOutcome.Expired ignored -> {
                            eventDispatcher.dispatch(outgoing);
                            expiredIds.add(candidate.reservationId());
                        }
                        case ReservationWriter.ExpireOutcome.AlreadyClosedOrModified ignored -> {
                            // Omitido sin error; ya cerrado o modificado concurrentemente.
                        }
                        case ReservationWriter.ExpireOutcome.ConcurrentConflict ignored -> {
                            // Omitido sin error; el siguiente barrido lo absorberá.
                        }
                        case ReservationWriter.ExpireOutcome.BrokenHoldInvariant ignored -> {
                            // Registrado como ERROR en el escritor; se omite sin fallar el lote.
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
                    || !clock.instant().isBefore(deadline)) {
                hasMore = true;
                break;
            }
            token = page.nextToken();
        }

        BatchSummary summary = new BatchSummary(expiredIds.size(), expiredIds, hasMore, clock.instant());
        return new Result.Completed(summary);
    }
}
