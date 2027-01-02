package com.urbanmove.rides.infrastructure.out.persistence.listing;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.ACTIVE_STATUS_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.s;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
import com.urbanmove.rides.infrastructure.out.persistence.item.RideItems;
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

/** Búsqueda paginada de viajes, del más reciente al más antiguo, por `gsi2`, `gsi1` o `Scan`. */
public final class RideListing {

    private final DynamoDbClient dynamo;
    private final String table;

    public RideListing(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    public RideReader.ListOutcome list(RideFilter filter, PageRequest page) {
        Optional<String> before = page.cursor().flatMap(RideCursor::tryDecode);
        if (page.cursor().isPresent() && before.isEmpty()) {
            return new RideReader.ListOutcome.InvalidCursor();
        }
        int oneMoreThanPage = page.limit() + 1;
        List<Ride> found = matching(filter, before.orElse(null), oneMoreThanPage);
        return new RideReader.ListOutcome.Listed(pageOf(found, page.limit()));
    }

    private static ListRides.RidePage pageOf(List<Ride> found, int limit) {
        if (found.size() <= limit) {
            return new ListRides.RidePage(found, Optional.empty());
        }
        List<Ride> items = found.subList(0, limit);
        String nextCursor = RideCursor.encode(sortKeyOf(items.getLast()));
        return new ListRides.RidePage(items, Optional.of(nextCursor));
    }

    private List<Ride> matching(RideFilter filter, String before, int wanted) {
        if (filter.userId().isPresent()) {
            String partition = RidesTable.userPartition(filter.userId().get().value());
            return fromIndex(new IndexPartition(GSI2, GSI2_PK, GSI2_SK, partition), filter, before, wanted);
        }
        if (filter.states().equals(Set.of(RideFilter.State.ACTIVE))) {
            return fromIndex(
                    new IndexPartition(GSI1, GSI1_PK, GSI1_SK, ACTIVE_STATUS_PARTITION), filter, before, wanted);
        }
        return fromScan(filter, before, wanted);
    }

    /** Recorre el índice solo hasta juntar los viajes pedidos. */
    private List<Ride> fromIndex(IndexPartition partition, RideFilter filter, String before, int wanted) {
        QueryRequest request = requestFor(partition, before, Math.max(wanted, 25));
        List<Ride> collected = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(request.toBuilder().exclusiveStartKey(startKey).build());
            collected.addAll(matches(response.items(), filter, wanted - collected.size()));
            startKey = nextStartKey(response.lastEvaluatedKey());
        } while (startKey != null && collected.size() < wanted);
        return collected;
    }

    /** El stream es perezoso: alcanzado el máximo, no convierte ningún elemento más. */
    private static List<Ride> matches(
            List<Map<String, AttributeValue>> items, RideFilter filter, int max) {
        return items.stream()
                .map(RideItems::fromItem)
                .filter(ride -> matchesFilters(ride, filter))
                .limit(max)
                .toList();
    }

    /** {@code null} cuando DynamoDB no deja más páginas. */
    private static Map<String, AttributeValue> nextStartKey(Map<String, AttributeValue> lastEvaluatedKey) {
        return lastEvaluatedKey.isEmpty() ? null : lastEvaluatedKey;
    }

    private QueryRequest requestFor(IndexPartition partition, String before, int pageSize) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":partition", s(partition.value()));
        String keyCondition = partition.partitionKey() + " = :partition";
        if (before != null) {
            keyCondition += " AND " + partition.sortKey() + " < :before";
            values.put(":before", s(before));
        }
        return QueryRequest.builder()
                .tableName(table)
                .indexName(partition.index())
                .keyConditionExpression(keyCondition)
                .expressionAttributeValues(values)
                .scanIndexForward(false)
                .limit(pageSize)
                .build();
    }

    private List<Ride> fromScan(RideFilter filter, String before, int wanted) {
        List<Ride> all = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanResponse response = dynamo.scan(ScanRequest.builder()
                    .tableName(table)
                    .filterExpression("entityType = :ride")
                    .expressionAttributeValues(Map.of(":ride", s("RIDE")))
                    .exclusiveStartKey(startKey)
                    .build());
            for (Map<String, AttributeValue> item : response.items()) {
                Ride ride = RideItems.fromItem(item);
                if (matchesFilters(ride, filter) && (before == null || sortKeyOf(ride).compareTo(before) < 0)) {
                    all.add(ride);
                }
            }
            startKey = nextStartKey(response.lastEvaluatedKey());
        } while (startKey != null);

        all.sort(Comparator.comparing(RideListing::sortKeyOf).reversed());
        return all.size() > wanted ? all.subList(0, wanted) : all;
    }

    private static boolean matchesFilters(Ride ride, RideFilter filter) {
        if (!filter.states().isEmpty() && !filter.states().contains(stateOf(ride))) {
            return false;
        }
        if (filter.vehicleId().isPresent() && !ride.vehicleId().equals(filter.vehicleId().get())) {
            return false;
        }
        if (filter.originZoneId().isPresent() && !ride.originZoneId().equals(filter.originZoneId().get())) {
            return false;
        }
        if (filter.destinationZoneId().isPresent()) {
            return ride instanceof FinishedRide finished
                    && finished.destinationZoneId().equals(filter.destinationZoneId().get());
        }
        return true;
    }

    private static RideFilter.State stateOf(Ride ride) {
        return switch (ride) {
            case ActiveRide _ -> RideFilter.State.ACTIVE;
            case FinishedRide _ -> RideFilter.State.FINISHED;
        };
    }

    private static String sortKeyOf(Ride ride) {
        return RidesTable.rideSortKey(ride.startedAt(), ride.rideId().value());
    }

    private record IndexPartition(String index, String partitionKey, String sortKey, String value) {}
}
