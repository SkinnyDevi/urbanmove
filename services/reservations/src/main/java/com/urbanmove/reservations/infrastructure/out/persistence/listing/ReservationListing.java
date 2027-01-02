package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader.ListOutcome;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/**
 * Listado paginado de reservas, de la más reciente a la más antigua, con lecturas acotadas por página.
 *
 * <p>En el listado global de reservas `ACTIVE` sobre `gsi1`, el orden descendente por `holdExpiresAt`
 * coincide con el orden descendente por `reservedAt` siempre que `RESERVATION_TTL_MINUTES` se mantenga
 * constante para las reservas activas.
 */
public final class ReservationListing {

    private final DynamoDbClient dynamo;
    private final String table;
    private final int historyDays;
    private final int maxItemsExamined;
    private final int maxDaysVisited;

    public ReservationListing(
            DynamoDbClient dynamo, String table, int historyDays, int maxItemsExamined, int maxDaysVisited) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.historyDays = requirePositive(historyDays, "listHistoryDays");
        this.maxItemsExamined = requirePositive(maxItemsExamined, "maxItemsExamined");
        this.maxDaysVisited = requirePositive(maxDaysVisited, "maxDaysVisited");
    }

    public ListOutcome list(ReservationFilter filter, PageRequest request, Instant now) {
        Optional<ReservationCursor.Token> cursor = request.cursor().flatMap(ReservationCursor::tryDecode);
        if (request.cursor().isPresent() && cursor.isEmpty()) {
            return new ListOutcome.InvalidCursor();
        }
        if (filter.userId().isPresent()) {
            ListingPage page = new ListingPage(
                    filter, request.limit(), now, maxItemsExamined, ReservationListing::creationCursor);
            return listByUser(filter.userId().get(), page, cursor.orElse(null));
        }
        if (filter.states().equals(Set.of(ReservationFilter.State.ACTIVE))) {
            ListingPage page = new ListingPage(
                    filter, request.limit(), now, maxItemsExamined, ReservationListing::expirationCursor);
            return listActive(page, cursor.orElse(null), ReservationsTable.activeExpirationUpperBound(now));
        }
        ListingPage page = new ListingPage(
                filter, request.limit(), now, maxItemsExamined, ReservationListing::creationCursor);
        return listByDay(page, cursor.orElse(null), now.atZone(ZoneOffset.UTC).toLocalDate());
    }

    private ListOutcome listByUser(UserId userId, ListingPage page, ReservationCursor.Token cursor) {
        return switch (cursor) {
            case null -> listWhole(page, IndexQuery.ofUser(userId, null));
            case ReservationCursor.SortKey last -> listWhole(page, IndexQuery.ofUser(userId, last.value()));
            case ReservationCursor.DayBoundary _, ReservationCursor.ActiveSortKey _ -> new ListOutcome.InvalidCursor();
        };
    }

    private ListOutcome listActive(ListingPage page, ReservationCursor.Token cursor, String lowerBound) {
        return switch (cursor) {
            case null -> listWhole(page, IndexQuery.ofActive(lowerBound, null));
            // Todo lo que quedaba tras el cursor ha caducado entre una página y la siguiente.
            case ReservationCursor.ActiveSortKey last when last.value().compareTo(lowerBound) <= 0 ->
                    new ListOutcome.Listed(page.asLast());
            case ReservationCursor.ActiveSortKey last -> listWhole(page, IndexQuery.ofActive(lowerBound, last));
            case ReservationCursor.SortKey _, ReservationCursor.DayBoundary _ -> new ListOutcome.InvalidCursor();
        };
    }

    private ListOutcome listByDay(ListingPage page, ReservationCursor.Token cursor, LocalDate today) {
        LocalDate latestDay = today.plusDays(1);
        LocalDate oldestDay = today.minusDays(historyDays - 1L);
        return switch (cursor) {
            case null -> walkDays(page, today, null, oldestDay);
            case ReservationCursor.SortKey last when !last.utcDate().isAfter(latestDay) ->
                    walkDays(page, last.utcDate(), last.value(), oldestDay);
            case ReservationCursor.DayBoundary boundary when !boundary.nextDay().isAfter(latestDay) ->
                    walkDays(page, boundary.nextDay(), null, oldestDay);
            case ReservationCursor.Token _ -> new ListOutcome.InvalidCursor();
        };
    }

    private ListOutcome walkDays(ListingPage page, LocalDate firstDay, String before, LocalDate oldestDay) {
        LocalDate day = firstDay;
        IndexQuery query = IndexQuery.ofDay(day, before);
        for (int daysVisited = 1; !day.isBefore(oldestDay); daysVisited++) {
            Optional<ListReservations.Page> closed = fill(page, query, day.isAfter(oldestDay));
            if (closed.isPresent()) {
                return new ListOutcome.Listed(closed.get());
            }
            day = day.minusDays(1);
            query = IndexQuery.ofDay(day, null);
            page.moveToDay(day);
            if (daysVisited >= maxDaysVisited && !day.isBefore(oldestDay)) {
                return new ListOutcome.Listed(page.withNextCursor());
            }
        }
        return new ListOutcome.Listed(page.asLast());
    }

    private ListOutcome listWhole(ListingPage page, IndexQuery query) {
        return new ListOutcome.Listed(fill(page, query, false).orElseGet(page::asLast));
    }

    /** Recorre el tramo hasta cerrar la página; vacío si el tramo se agota antes. */
    private Optional<ListReservations.Page> fill(ListingPage page, IndexQuery query, boolean moreAfterQuery) {
        Map<String, AttributeValue> startKey = query.startKey();
        do {
            int fetchLimit = page.fetchLimit(query.readsOnlyActive());
            QueryResponse response = dynamo.query(query.request(table, fetchLimit, startKey));
            startKey = nextStartKey(response.lastEvaluatedKey());
            Iterator<Map<String, AttributeValue>> items = response.items().iterator();
            while (items.hasNext()) {
                if (!page.examine(ReservationItems.fromItem(items.next()))) {
                    return Optional.of(page.withNextCursor());
                }
                if (page.budgetSpent()) {
                    boolean morePossible = items.hasNext() || startKey != null || moreAfterQuery;
                    return Optional.of(morePossible ? page.withNextCursor() : page.asLast());
                }
            }
        } while (startKey != null);
        return Optional.empty();
    }

    /** {@code null} cuando DynamoDB no deja más páginas. */
    private static Map<String, AttributeValue> nextStartKey(Map<String, AttributeValue> lastEvaluatedKey) {
        return lastEvaluatedKey.isEmpty() ? null : lastEvaluatedKey;
    }

    private static String creationCursor(Reservation reservation) {
        return ReservationCursor.encodeSortKey(ReservationsTable.userReservationSortKey(
                reservation.reservedAt(), reservation.reservationId().value()));
    }

    private static String expirationCursor(Reservation reservation) {
        return ReservationCursor.encodeActiveSortKey(ReservationsTable.activeExpirationSortKey(
                reservation.expiresAt(), reservation.reservationId().value()));
    }

    private static int requirePositive(int value, String name) {
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be >= 1");
        }
        return value;
    }
}
