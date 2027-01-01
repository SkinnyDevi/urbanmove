package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** Página en construcción: reservas que cumplen el filtro, elementos examinados y cursor del último. */
final class ListingPage {

    private static final int FILTERED_FETCH_SIZE = 25;

    private final ReservationFilter filter;
    private final int limit;
    private final Instant now;
    private final int maxItemsExamined;
    private final Function<Reservation, String> cursorOf;
    private final List<Reservation> collected = new ArrayList<>();
    private Optional<String> lastCursor = Optional.empty();
    private int itemsExamined;

    ListingPage(
            ReservationFilter filter,
            int limit,
            Instant now,
            int maxItemsExamined,
            Function<Reservation, String> cursorOf) {
        this.filter = filter;
        this.limit = limit;
        this.now = now;
        this.maxItemsExamined = maxItemsExamined;
        this.cursorOf = cursorOf;
    }

    /** Uno más de los que caben, para saber si hay otra página; si el filtro puede descartar, lotes mayores. */
    int fetchLimit(boolean readingOnlyActive) {
        boolean discardsItems = filter.vehicleId().isPresent()
                || filter.zoneId().isPresent()
                || (!filter.states().isEmpty() && !readingOnlyActive);
        int needed = Math.max(limit - collected.size(), 0) + 1;
        int desired = discardsItems ? Math.max(needed, FILTERED_FETCH_SIZE) : needed;
        return Math.max(1, Math.min(maxItemsExamined - itemsExamined, desired));
    }

    /**
     * Examina la reserva tal y como se ve en `now`; {@code false} si cumple el filtro pero ya no cabe.
     *
     * <p>El cursor avanza también sobre las descartadas, para que la página siguiente no las vuelva a leer.
     */
    boolean examine(Reservation stored) {
        itemsExamined++;
        Reservation reservation = stored.projectIfExpired(now);
        if (matchesFilter(reservation)) {
            if (collected.size() >= limit) {
                return false;
            }
            collected.add(reservation);
        }
        lastCursor = Optional.of(cursorOf.apply(reservation));
        return true;
    }

    boolean budgetSpent() {
        return itemsExamined >= maxItemsExamined;
    }

    void moveToDay(LocalDate day) {
        lastCursor = Optional.of(ReservationCursor.encodeDayBoundary(day));
    }

    ListReservations.Page withNextCursor() {
        return new ListReservations.Page(collected, lastCursor);
    }

    ListReservations.Page asLast() {
        return new ListReservations.Page(collected, Optional.empty());
    }

    private boolean matchesFilter(Reservation reservation) {
        if (!filter.states().isEmpty() && !filter.states().contains(stateOf(reservation))) {
            return false;
        }
        if (filter.vehicleId().isPresent() && !reservation.vehicleId().equals(filter.vehicleId().get())) {
            return false;
        }
        return filter.zoneId().isEmpty() || reservation.zoneId().equals(filter.zoneId().get());
    }

    private static ReservationFilter.State stateOf(Reservation reservation) {
        return switch (reservation) {
            case ActiveReservation _ -> ReservationFilter.State.ACTIVE;
            case CancelledReservation _ -> ReservationFilter.State.CANCELLED;
            case ExpiredReservation _ -> ReservationFilter.State.EXPIRED;
            case ConvertedReservation _ -> ReservationFilter.State.CONVERTED;
        };
    }
}
