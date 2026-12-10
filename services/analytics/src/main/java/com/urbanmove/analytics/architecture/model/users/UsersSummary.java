package com.urbanmove.analytics.architecture.model.users;

/** Resumen agregado de usuarios en un periodo (`dm_users`). */
public record UsersSummary(
        int registeredUsersCount,
        int activeUsersCount,
        int totalRidesCount,
        int totalCancellationsCount,
        int totalExpirationsCount) {

    public static final UsersSummary ZERO = new UsersSummary(0, 0, 0, 0, 0);
}
