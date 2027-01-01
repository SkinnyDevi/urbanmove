package com.urbanmove.reservations.architecture.usecases.expiration;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.expiration.ExpireReservations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Barrido en curso: lo que lleva hecho y las cotas que deciden cuándo parar. */
final class ExpirationSweep {

    private static final int CANDIDATE_MULTIPLIER = 3;
    private static final int MAX_PAGE_SIZE = 200;

    private final Instant startedAt;
    private final Instant pageCutoff;
    private final Instant candidateCutoff;
    private final int maxBatchSize;
    private final List<ReservationId> expired = new ArrayList<>();
    private int examined;

    ExpirationSweep(Instant startedAt, SweepBudget budget, int maxBatchSize) {
        Instant deadline = startedAt.plus(budget.timeBudget());
        this.startedAt = startedAt;
        this.pageCutoff = deadline.minus(budget.worstCasePerPage());
        this.candidateCutoff = deadline.minus(budget.worstCasePerCandidate());
        this.maxBatchSize = maxBatchSize;
    }

    Instant startedAt() {
        return startedAt;
    }

    int pageLimit() {
        return Math.min(maxBatchSize + 1, MAX_PAGE_SIZE);
    }

    boolean hasTimeForPage(Instant now) {
        return now.isBefore(pageCutoff);
    }

    boolean canExamineAnother(Instant now) {
        return expired.size() < maxBatchSize
                && examined < maxBatchSize * CANDIDATE_MULTIPLIER
                && now.isBefore(candidateCutoff);
    }

    void countExamined() {
        examined++;
    }

    void countExpired(ReservationId reservationId) {
        expired.add(reservationId);
    }

    ExpireReservations.BatchSummary summary(boolean hasMore, Instant finishedAt) {
        return new ExpireReservations.BatchSummary(expired.size(), expired, hasMore, finishedAt);
    }
}
