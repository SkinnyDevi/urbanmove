package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationItems.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI3_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/**
 * Adaptador DynamoDB de lectura consistente por clave, consultas acotadas por `gsi1`/`gsi2`/`gsi3`
 * y proyección perezosa.
 *
 * <p>En el listado global de reservas `ACTIVE` sobre `gsi1`, el orden descendente por `holdExpiresAt`
 * coincide con el orden descendente por `reservedAt` siempre que `RESERVATION_TTL_MINUTES` se mantenga
 * constante para las reservas activas.
 */
public final class DynamoReservationReader implements ReservationReader, ExpirationCandidates {

    public static final int DEFAULT_LIST_HISTORY_DAYS = 90;
    public static final int DEFAULT_MAX_ITEMS_EXAMINED = 500;
    public static final int DEFAULT_MAX_DAYS_VISITED = 14;

    private final DynamoDbClient dynamo;
    private final String table;
    private final int listHistoryDays;
    private final int maxItemsExamined;
    private final int maxDaysVisited;

    public DynamoReservationReader(DynamoDbClient dynamo, String table) {
        this(dynamo, table, DEFAULT_LIST_HISTORY_DAYS, DEFAULT_MAX_ITEMS_EXAMINED, DEFAULT_MAX_DAYS_VISITED);
    }

    public DynamoReservationReader(DynamoDbClient dynamo, String table, int listHistoryDays) {
        this(dynamo, table, listHistoryDays, DEFAULT_MAX_ITEMS_EXAMINED, DEFAULT_MAX_DAYS_VISITED);
    }

    public DynamoReservationReader(
            DynamoDbClient dynamo,
            String table,
            int listHistoryDays,
            int maxItemsExamined,
            int maxDaysVisited) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        if (listHistoryDays < 1) {
            throw new IllegalArgumentException("listHistoryDays must be >= 1");
        }
        if (maxItemsExamined < 1) {
            throw new IllegalArgumentException("maxItemsExamined must be >= 1");
        }
        if (maxDaysVisited < 1) {
            throw new IllegalArgumentException("maxDaysVisited must be >= 1");
        }
        this.listHistoryDays = listHistoryDays;
        this.maxItemsExamined = maxItemsExamined;
        this.maxDaysVisited = maxDaysVisited;
    }

    @Override
    public Lookup<Reservation> findById(ReservationId reservationId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.reservationKey(reservationId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(ReservationItems.fromItem(item));
    }

    @Override
    public VehicleHold findVehicleHold(VehicleId vehicleId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.vehicleHoldKey(vehicleId.value()));
        if (item == null || item.isEmpty()) {
            return new EmptyHold(vehicleId);
        }
        return ReservationItems.vehicleHoldFromItem(vehicleId, item);
    }

    @Override
    public Lookup<UserHold> findUserHold(UserId userId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.userHoldKey(userId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(ReservationItems.userHoldFromItem(userId, item));
    }

    @Override
    public Lookup<ActiveRideMarker> findActiveRide(VehicleId vehicleId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.vehicleRideKey(vehicleId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(ReservationItems.activeRideFromItem(vehicleId, item));
    }

    @Override
    public Lookup<EndedRideTombstone> findEndedRide(RideId rideId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.rideEndedKey(rideId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(ReservationItems.rideEndedFromItem(rideId, item));
    }

    @Override
    public ExpirationCandidates.CandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken) {
        Map<String, AttributeValue> values = Map.of(
                ":active", s(ACTIVE_EXPIRATIONS_PARTITION),
                ":upper", s(ReservationsTable.activeExpirationUpperBound(upToInclusive)));

        QueryRequest.Builder builder = QueryRequest.builder()
                .tableName(table)
                .indexName(GSI1)
                .keyConditionExpression(GSI1_PK + " = :active AND " + GSI1_SK + " <= :upper")
                .expressionAttributeValues(values)
                .limit(pageLimit)
                .overrideConfiguration(c -> c.apiCallTimeout(AwsClients.SWEEP_QUERY_TIMEOUT)
                        .apiCallAttemptTimeout(AwsClients.SWEEP_QUERY_TIMEOUT));

        if (continuationToken.isPresent()) {
            String gsi1sk = continuationToken.get();
            int sep = gsi1sk.indexOf('#');
            if (sep > 0 && sep + 1 < gsi1sk.length()) {
                String resId = gsi1sk.substring(sep + 1);
                builder.exclusiveStartKey(Map.of(
                        PK, s(ReservationsTable.reservationKey(resId)),
                        GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION),
                        GSI1_SK, s(gsi1sk)));
            }
        }

        QueryResponse response = dynamo.query(builder.build());
        List<ActiveReservation> candidates = new ArrayList<>();
        for (Map<String, AttributeValue> item : response.items()) {
            if (ReservationItems.fromItem(item) instanceof ActiveReservation active) {
                candidates.add(active);
            }
        }
        Optional<String> nextToken = Optional.empty();
        if (response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()) {
            AttributeValue lastSk = response.lastEvaluatedKey().get(GSI1_SK);
            if (lastSk != null && lastSk.s() != null) {
                nextToken = Optional.of(lastSk.s());
            }
        }
        return new ExpirationCandidates.CandidatePage(candidates, nextToken);
    }

    @Override
    public ListOutcome list(ReservationFilter filter, PageRequest page, Instant now) {
        return list(new SearchQuery(
                filter.states(), filter.userId(), filter.vehicleId(), filter.zoneId(), page.limit(), page.cursor(), now));
    }

    private record SearchQuery(
            Set<ReservationFilter.State> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> zoneId,
            int limit,
            Optional<String> cursor,
            Instant now) {}

    private ListOutcome list(SearchQuery query) {
        ReservationCursor.Token cursorToken = null;
        if (query.cursor().isPresent()) {
            Optional<ReservationCursor.Token> decoded = ReservationCursor.tryDecode(query.cursor().get());
            if (decoded.isEmpty()) {
                return new ListOutcome.InvalidCursor();
            }
            cursorToken = decoded.get();
        }

        if (query.userId().isPresent()) {
            String before = null;
            if (cursorToken != null) {
                if (!(cursorToken instanceof ReservationCursor.SortKey sk)) {
                    return new ListOutcome.InvalidCursor();
                }
                before = sk.value();
            }
            return listByUserGsi2(query.userId().get(), query, before);
        }
        if (query.statuses().equals(Set.of(ReservationFilter.State.ACTIVE))) {
            ReservationCursor.ActiveSortKey activeCursor = null;
            if (cursorToken != null) {
                if (!(cursorToken instanceof ReservationCursor.ActiveSortKey ask)) {
                    return new ListOutcome.InvalidCursor();
                }
                activeCursor = ask;
            }
            return listActiveGlobalGsi1(query, activeCursor);
        }
        return listAllAdminGsi3(query, cursorToken);
    }

    private ListOutcome listByUserGsi2(UserId userId, SearchQuery query, String before) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":user", s(ReservationsTable.userPartition(userId.value())));
        String keyCondition = GSI2_PK + " = :user";
        if (before != null) {
            keyCondition += " AND " + GSI2_SK + " < :before";
            values.put(":before", s(before));
        }

        boolean hasFilters = hasSecondaryFilters(query, true);
        List<Reservation> collected = new ArrayList<>();
        Optional<String> lastCursor = Optional.empty();
        int itemsExamined = 0;
        Map<String, AttributeValue> startKey = null;

        while (true) {
            int remainingBudget = maxItemsExamined - itemsExamined;
            int fetchLimit = computeFetchLimit(remainingBudget, query.limit() - collected.size(), hasFilters);
            QueryResponse response = dynamo.query(QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI2)
                    .keyConditionExpression(keyCondition)
                    .expressionAttributeValues(values)
                    .scanIndexForward(false)
                    .limit(fetchLimit)
                    .exclusiveStartKey(startKey)
                    .build());

            List<Map<String, AttributeValue>> items = response.items();
            boolean hasMoreInDynamo = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty();

            for (int i = 0; i < items.size(); i++) {
                itemsExamined++;
                Reservation raw = ReservationItems.fromItem(items.get(i));
                String sk = sortKeyOf(raw);
                Reservation projected = raw.projectIfExpired(query.now());
                if (matchesFilters(projected, query)) {
                    if (collected.size() < query.limit()) {
                        collected.add(projected);
                        lastCursor = Optional.of(ReservationCursor.encodeSortKey(sk));
                    } else {
                        return new ListOutcome.Listed(new ListReservations.Page(collected, lastCursor));
                    }
                } else {
                    lastCursor = Optional.of(ReservationCursor.encodeSortKey(sk));
                }
                if (itemsExamined >= maxItemsExamined) {
                    boolean morePossible = i < items.size() - 1 || hasMoreInDynamo;
                    return new ListOutcome.Listed(
                            new ListReservations.Page(collected, morePossible ? lastCursor : Optional.empty()));
                }
            }

            if (!hasMoreInDynamo) {
                return new ListOutcome.Listed(new ListReservations.Page(collected, Optional.empty()));
            }
            startKey = response.lastEvaluatedKey();
        }
    }

    private ListOutcome listActiveGlobalGsi1(SearchQuery query, ReservationCursor.ActiveSortKey activeCursor) {
        String lowerBound = ReservationsTable.activeExpirationUpperBound(query.now());
        if (activeCursor != null && activeCursor.value().compareTo(lowerBound) <= 0) {
            return new ListOutcome.Listed(new ListReservations.Page(List.of(), Optional.empty()));
        }

        Map<String, AttributeValue> values = Map.of(
                ":active", s(ACTIVE_EXPIRATIONS_PARTITION),
                ":lower", s(lowerBound));
        Map<String, AttributeValue> startKey = activeCursor == null
                ? null
                : Map.of(
                        PK, s(ReservationsTable.reservationKey(activeCursor.reservationId())),
                        GSI1_PK, s(ACTIVE_EXPIRATIONS_PARTITION),
                        GSI1_SK, s(activeCursor.value()));

        boolean hasFilters = query.vehicleId().isPresent() || query.zoneId().isPresent();
        List<Reservation> collected = new ArrayList<>();
        Optional<String> lastCursor = Optional.empty();
        int itemsExamined = 0;

        while (true) {
            int remainingBudget = maxItemsExamined - itemsExamined;
            int fetchLimit = computeFetchLimit(remainingBudget, query.limit() - collected.size(), hasFilters);
            QueryResponse response = dynamo.query(QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI1)
                    .keyConditionExpression(GSI1_PK + " = :active AND " + GSI1_SK + " > :lower")
                    .expressionAttributeValues(values)
                    .scanIndexForward(false)
                    .limit(fetchLimit)
                    .exclusiveStartKey(startKey)
                    .build());

            List<Map<String, AttributeValue>> items = response.items();
            boolean hasMoreInDynamo = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty();

            for (int i = 0; i < items.size(); i++) {
                itemsExamined++;
                Reservation raw = ReservationItems.fromItem(items.get(i));
                String gsi1sk = ReservationsTable.activeExpirationSortKey(
                        raw.expiresAt(), raw.reservationId().value());
                Reservation projected = raw.projectIfExpired(query.now());
                if (matchesFilters(projected, query)) {
                    if (collected.size() < query.limit()) {
                        collected.add(projected);
                        lastCursor = Optional.of(ReservationCursor.encodeActiveSortKey(gsi1sk));
                    } else {
                        return new ListOutcome.Listed(new ListReservations.Page(collected, lastCursor));
                    }
                } else {
                    lastCursor = Optional.of(ReservationCursor.encodeActiveSortKey(gsi1sk));
                }
                if (itemsExamined >= maxItemsExamined) {
                    boolean morePossible = i < items.size() - 1 || hasMoreInDynamo;
                    return new ListOutcome.Listed(
                            new ListReservations.Page(collected, morePossible ? lastCursor : Optional.empty()));
                }
            }

            if (!hasMoreInDynamo) {
                return new ListOutcome.Listed(new ListReservations.Page(collected, Optional.empty()));
            }
            startKey = response.lastEvaluatedKey();
        }
    }

    private ListOutcome listAllAdminGsi3(SearchQuery query, ReservationCursor.Token cursorToken) {
        LocalDate today = query.now().atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate minDay = today.minusDays(listHistoryDays - 1L);

        LocalDate day;
        String beforeSortKey;
        if (cursorToken == null) {
            day = today;
            beforeSortKey = null;
        } else if (cursorToken instanceof ReservationCursor.SortKey sk) {
            if (sk.utcDate().isAfter(today.plusDays(1))) {
                return new ListOutcome.InvalidCursor();
            }
            day = sk.utcDate();
            beforeSortKey = sk.value();
        } else if (cursorToken instanceof ReservationCursor.DayBoundary db) {
            if (db.nextDay().isAfter(today.plusDays(1))) {
                return new ListOutcome.InvalidCursor();
            }
            day = db.nextDay();
            beforeSortKey = null;
        } else {
            return new ListOutcome.InvalidCursor();
        }

        if (day.isBefore(minDay)) {
            return new ListOutcome.Listed(new ListReservations.Page(List.of(), Optional.empty()));
        }

        boolean hasFilters = hasSecondaryFilters(query, true);
        List<Reservation> collected = new ArrayList<>();
        Optional<String> lastCursor = Optional.empty();
        int itemsExamined = 0;
        int daysVisited = 0;

        while (!day.isBefore(minDay)) {
            Map<String, AttributeValue> values = new HashMap<>();
            values.put(":day", s(ReservationsTable.dailyReservationsPartition(day)));
            String keyCondition = GSI3_PK + " = :day";
            if (beforeSortKey != null) {
                keyCondition += " AND " + GSI3_SK + " < :before";
                values.put(":before", s(beforeSortKey));
            }

            Map<String, AttributeValue> startKey = null;
            while (true) {
                int remainingBudget = maxItemsExamined - itemsExamined;
                int fetchLimit = computeFetchLimit(remainingBudget, query.limit() - collected.size(), hasFilters);
                QueryResponse response = dynamo.query(QueryRequest.builder()
                        .tableName(table)
                        .indexName(GSI3)
                        .keyConditionExpression(keyCondition)
                        .expressionAttributeValues(values)
                        .scanIndexForward(false)
                        .limit(fetchLimit)
                        .exclusiveStartKey(startKey)
                        .build());

                List<Map<String, AttributeValue>> items = response.items();
                boolean hasMoreInDynamo = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty();

                for (int i = 0; i < items.size(); i++) {
                    itemsExamined++;
                    Reservation raw = ReservationItems.fromItem(items.get(i));
                    String sk = sortKeyOf(raw);
                    Reservation projected = raw.projectIfExpired(query.now());
                    if (matchesFilters(projected, query)) {
                        if (collected.size() < query.limit()) {
                            collected.add(projected);
                            lastCursor = Optional.of(ReservationCursor.encodeSortKey(sk));
                        } else {
                            return new ListOutcome.Listed(new ListReservations.Page(collected, lastCursor));
                        }
                    } else {
                        lastCursor = Optional.of(ReservationCursor.encodeSortKey(sk));
                    }
                    if (itemsExamined >= maxItemsExamined) {
                        boolean morePossible = i < items.size() - 1 || hasMoreInDynamo || day.isAfter(minDay);
                        return new ListOutcome.Listed(
                                new ListReservations.Page(collected, morePossible ? lastCursor : Optional.empty()));
                    }
                }

                if (!hasMoreInDynamo) {
                    break;
                }
                startKey = response.lastEvaluatedKey();
            }

            daysVisited++;
            LocalDate nextDay = day.minusDays(1);
            if (nextDay.isBefore(minDay)) {
                return new ListOutcome.Listed(new ListReservations.Page(collected, Optional.empty()));
            }
            lastCursor = Optional.of(ReservationCursor.encodeDayBoundary(nextDay));
            if (daysVisited >= maxDaysVisited) {
                return new ListOutcome.Listed(new ListReservations.Page(collected, lastCursor));
            }
            day = nextDay;
            beforeSortKey = null;
        }

        return new ListOutcome.Listed(new ListReservations.Page(collected, Optional.empty()));
    }

    private static int computeFetchLimit(int remainingBudget, int remainingToFill, boolean hasFilters) {
        int needed = Math.max(remainingToFill, 0) + 1;
        int desired = hasFilters ? Math.max(needed, 25) : needed;
        return Math.max(1, Math.min(remainingBudget, desired));
    }

    private static boolean hasSecondaryFilters(SearchQuery query, boolean includeStatuses) {
        return (includeStatuses && !query.statuses().isEmpty())
                || query.vehicleId().isPresent()
                || query.zoneId().isPresent();
    }

    private Map<String, AttributeValue> consistentGet(String pk) {
        return dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(pk))))
                .item();
    }

    private static boolean matchesFilters(Reservation reservation, SearchQuery query) {
        if (!query.statuses().isEmpty() && !query.statuses().contains(stateOf(reservation))) {
            return false;
        }
        if (query.vehicleId().isPresent() && !reservation.vehicleId().equals(query.vehicleId().get())) {
            return false;
        }
        return query.zoneId().isEmpty() || reservation.zoneId().equals(query.zoneId().get());
    }

    private static ReservationFilter.State stateOf(Reservation reservation) {
        return switch (reservation) {
            case ActiveReservation _ -> ReservationFilter.State.ACTIVE;
            case CancelledReservation _ -> ReservationFilter.State.CANCELLED;
            case ExpiredReservation _ -> ReservationFilter.State.EXPIRED;
            case ConvertedReservation _ -> ReservationFilter.State.CONVERTED;
        };
    }

    private static String sortKeyOf(Reservation reservation) {
        return ReservationsTable.userReservationSortKey(
                reservation.reservedAt(), reservation.reservationId().value());
    }
}
