package com.urbanmove.reservations.architecture.usecases.expiration;

import java.time.Duration;

/** Tiempo total del barrido y peor caso de cada operación, para no empezar una que no quepa. */
public record SweepBudget(Duration timeBudget, Duration worstCasePerPage, Duration worstCasePerCandidate) {

    public static final Duration DEFAULT_TIME_BUDGET = Duration.ofMillis(2_500);
    public static final Duration DEFAULT_WORST_CASE_PER_PAGE = Duration.ofMillis(400);
    public static final Duration DEFAULT_WORST_CASE_PER_CANDIDATE = Duration.ofMillis(800);

    public SweepBudget {
        if (timeBudget.isNegative() || timeBudget.isZero()) {
            throw new IllegalArgumentException("timeBudget must be positive");
        }
        requireWithin(timeBudget, worstCasePerPage, "worstCasePerPage");
        requireWithin(timeBudget, worstCasePerCandidate, "worstCasePerCandidate");
    }

    public static SweepBudget standard() {
        return lasting(DEFAULT_TIME_BUDGET);
    }

    public static SweepBudget lasting(Duration timeBudget) {
        return new SweepBudget(timeBudget, DEFAULT_WORST_CASE_PER_PAGE, DEFAULT_WORST_CASE_PER_CANDIDATE);
    }

    private static void requireWithin(Duration timeBudget, Duration worstCase, String name) {
        if (worstCase.isNegative()) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
        if (timeBudget.compareTo(worstCase) <= 0) {
            throw new IllegalArgumentException("timeBudget must exceed " + name);
        }
    }
}
