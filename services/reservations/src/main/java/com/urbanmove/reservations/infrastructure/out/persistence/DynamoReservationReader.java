package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationItems.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.ACTIVE_EXPIRATIONS_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI2_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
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
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

/** Adaptador DynamoDB de lectura consistente por clave, consultas por `gsi1`/`gsi2` y proyección perezosa. */
public final class DynamoReservationReader implements ReservationReader {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoReservationReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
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
            return new VehicleHold.Empty(vehicleId);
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
    public ExpirationCandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken) {
        Map<String, AttributeValue> values = Map.of(
                ":active", s(ACTIVE_EXPIRATIONS_PARTITION),
                ":upper", s(ReservationsTable.activeExpirationUpperBound(upToInclusive)));

        QueryRequest.Builder builder = QueryRequest.builder()
                .tableName(table)
                .indexName(GSI1)
                .keyConditionExpression(GSI1_PK + " = :active AND " + GSI1_SK + " <= :upper")
                .expressionAttributeValues(values)
                .limit(pageLimit);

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
        List<Reservation.Active> candidates = new ArrayList<>();
        for (Map<String, AttributeValue> item : response.items()) {
            if (ReservationItems.fromItem(item) instanceof Reservation.Active active) {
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
        return new ExpirationCandidatePage(candidates, nextToken);
    }

    @Override
    public ListOutcome list(SearchQuery query) {
        String before = null;
        if (query.cursor().isPresent()) {
            Optional<String> decoded = ReservationCursor.tryDecode(query.cursor().get());
            if (decoded.isEmpty()) {
                return new ListOutcome.InvalidCursor();
            }
            before = decoded.get();
        }

        List<Reservation> found;
        if (query.userId().isPresent()) {
            found = listByUserGsi2(query.userId().get(), query, before);
        } else if (query.statuses().equals(Set.of(StateFilter.ACTIVE))) {
            found = listActiveGlobalGsi1(query, before);
        } else {
            found = listAllAdminScan(query, before);
        }

        boolean hasMore = found.size() > query.limit();
        List<Reservation> pageItems = hasMore ? found.subList(0, query.limit()) : found;
        Optional<String> nextCursor = hasMore
                ? Optional.of(ReservationCursor.encode(sortKeyOf(pageItems.get(pageItems.size() - 1))))
                : Optional.empty();
        return new ListOutcome.Listed(new ReservationPage(pageItems, nextCursor));
    }

    private List<Reservation> listByUserGsi2(UserId userId, SearchQuery query, String before) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":user", s(ReservationsTable.userPartition(userId.value())));
        String keyCondition = GSI2_PK + " = :user";
        if (before != null) {
            keyCondition += " AND " + GSI2_SK + " < :before";
            values.put(":before", s(before));
        }

        int wanted = query.limit() + 1;
        List<Reservation> collected = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI2)
                    .keyConditionExpression(keyCondition)
                    .expressionAttributeValues(values)
                    .scanIndexForward(false)
                    .limit(Math.max(wanted, 25))
                    .exclusiveStartKey(startKey)
                    .build());
            for (Map<String, AttributeValue> item : response.items()) {
                Reservation projected = ReservationItems.fromItem(item).projectIfExpired(query.now());
                if (matchesFilters(projected, query)) {
                    collected.add(projected);
                    if (collected.size() >= wanted) {
                        return collected;
                    }
                }
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
        return collected;
    }

    private List<Reservation> listActiveGlobalGsi1(SearchQuery query, String before) {
        List<Reservation> all = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI1)
                    .keyConditionExpression(GSI1_PK + " = :active")
                    .expressionAttributeValues(Map.of(":active", s(ACTIVE_EXPIRATIONS_PARTITION)))
                    .exclusiveStartKey(startKey)
                    .build());
            for (Map<String, AttributeValue> item : response.items()) {
                Reservation projected = ReservationItems.fromItem(item).projectIfExpired(query.now());
                if (matchesFilters(projected, query)) {
                    String sk = sortKeyOf(projected);
                    if (before == null || sk.compareTo(before) < 0) {
                        all.add(projected);
                    }
                }
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);

        all.sort(Comparator.comparing(DynamoReservationReader::sortKeyOf).reversed());
        int wanted = query.limit() + 1;
        return all.size() > wanted ? all.subList(0, wanted) : all;
    }

    private List<Reservation> listAllAdminScan(SearchQuery query, String before) {
        List<Reservation> all = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanResponse response = dynamo.scan(ScanRequest.builder()
                    .tableName(table)
                    .filterExpression("entityType = :res")
                    .expressionAttributeValues(Map.of(":res", s("RESERVATION")))
                    .exclusiveStartKey(startKey)
                    .build());
            for (Map<String, AttributeValue> item : response.items()) {
                Reservation projected = ReservationItems.fromItem(item).projectIfExpired(query.now());
                if (matchesFilters(projected, query)) {
                    String sk = sortKeyOf(projected);
                    if (before == null || sk.compareTo(before) < 0) {
                        all.add(projected);
                    }
                }
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);

        all.sort(Comparator.comparing(DynamoReservationReader::sortKeyOf).reversed());
        int wanted = query.limit() + 1;
        return all.size() > wanted ? all.subList(0, wanted) : all;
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

    private static StateFilter stateOf(Reservation reservation) {
        return switch (reservation) {
            case Reservation.Active ignored -> StateFilter.ACTIVE;
            case Reservation.Cancelled ignored -> StateFilter.CANCELLED;
            case Reservation.Expired ignored -> StateFilter.EXPIRED;
            case Reservation.Converted ignored -> StateFilter.CONVERTED;
        };
    }

    private static String sortKeyOf(Reservation reservation) {
        return ReservationsTable.userReservationSortKey(
                reservation.reservedAt(), reservation.reservationId().value());
    }
}
