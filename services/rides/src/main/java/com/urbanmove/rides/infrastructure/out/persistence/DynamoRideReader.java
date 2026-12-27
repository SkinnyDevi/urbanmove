package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RideItems.requiredString;
import static com.urbanmove.rides.infrastructure.out.persistence.RideItems.s;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.ACTIVE_STATUS_PARTITION;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI1_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_PK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.GSI2_SK;
import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;

import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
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

/** Adaptador DynamoDB de lectura consistente por clave y consultas paginadas por `gsi2`, `gsi1` o `Scan`. */
public final class DynamoRideReader implements RideReader {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoRideReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public Lookup<Ride> findById(RideId rideId) {
        Map<String, AttributeValue> item = consistentGet(RidesTable.rideKey(rideId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(RideItems.fromItem(item));
    }

    @Override
    public Lookup<RideId> findActiveVehicleRide(VehicleId vehicleId) {
        Map<String, AttributeValue> item = consistentGet(RidesTable.vehicleRideKey(vehicleId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new RideId(requiredString(item, "rideId")));
    }

    @Override
    public Lookup<RideId> findActiveUserRide(UserId userId) {
        Map<String, AttributeValue> item = consistentGet(RidesTable.userRideKey(userId.value()));
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new RideId(requiredString(item, "rideId")));
    }

    @Override
    public ListOutcome list(SearchQuery query) {
        String before = null;
        if (query.cursor().isPresent()) {
            Optional<String> decoded = RideCursor.tryDecode(query.cursor().get());
            if (decoded.isEmpty()) {
                return new ListOutcome.InvalidCursor();
            }
            before = decoded.get();
        }

        List<Ride> found;
        if (query.userId().isPresent()) {
            found = listByUserGsi2(query.userId().get(), query, before);
        } else if (query.statuses().equals(Set.of(ListRides.StateFilter.ACTIVE))) {
            found = listActiveGlobalGsi1(query, before);
        } else {
            found = listAllAdminScan(query, before);
        }

        boolean hasMore = found.size() > query.limit();
        List<Ride> pageItems = hasMore ? found.subList(0, query.limit()) : found;
        Optional<String> nextCursor = hasMore
                ? Optional.of(RideCursor.encode(sortKeyOf(pageItems.get(pageItems.size() - 1))))
                : Optional.empty();
        return new ListOutcome.Listed(new ListRides.RidePage(pageItems, nextCursor));
    }

    private List<Ride> listByUserGsi2(UserId userId, SearchQuery query, String before) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":user", s(RidesTable.userPartition(userId.value())));
        String keyCondition = GSI2_PK + " = :user";
        if (before != null) {
            keyCondition += " AND " + GSI2_SK + " < :before";
            values.put(":before", s(before));
        }

        int wanted = query.limit() + 1;
        List<Ride> collected = new ArrayList<>();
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
                Ride ride = RideItems.fromItem(item);
                if (matchesFilters(ride, query)) {
                    collected.add(ride);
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

    private List<Ride> listActiveGlobalGsi1(SearchQuery query, String before) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":active", s(ACTIVE_STATUS_PARTITION));
        String keyCondition = GSI1_PK + " = :active";
        if (before != null) {
            keyCondition += " AND " + GSI1_SK + " < :before";
            values.put(":before", s(before));
        }

        int wanted = query.limit() + 1;
        List<Ride> collected = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(QueryRequest.builder()
                    .tableName(table)
                    .indexName(GSI1)
                    .keyConditionExpression(keyCondition)
                    .expressionAttributeValues(values)
                    .scanIndexForward(false)
                    .limit(Math.max(wanted, 25))
                    .exclusiveStartKey(startKey)
                    .build());
            for (Map<String, AttributeValue> item : response.items()) {
                Ride ride = RideItems.fromItem(item);
                if (matchesFilters(ride, query)) {
                    collected.add(ride);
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

    private List<Ride> listAllAdminScan(SearchQuery query, String before) {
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
                if (matchesFilters(ride, query)) {
                    String sk = sortKeyOf(ride);
                    if (before == null || sk.compareTo(before) < 0) {
                        all.add(ride);
                    }
                }
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);

        all.sort(Comparator.comparing(DynamoRideReader::sortKeyOf).reversed());
        int wanted = query.limit() + 1;
        return all.size() > wanted ? all.subList(0, wanted) : all;
    }

    private Map<String, AttributeValue> consistentGet(String pk) {
        return dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(pk))))
                .item();
    }

    private static boolean matchesFilters(Ride ride, SearchQuery query) {
        if (!query.statuses().isEmpty() && !query.statuses().contains(stateOf(ride))) {
            return false;
        }
        if (query.vehicleId().isPresent() && !ride.vehicleId().equals(query.vehicleId().get())) {
            return false;
        }
        if (query.originZoneId().isPresent() && !ride.originZoneId().equals(query.originZoneId().get())) {
            return false;
        }
        if (query.destinationZoneId().isPresent()) {
            return ride instanceof Ride.Finished finished
                    && finished.destinationZoneId().equals(query.destinationZoneId().get());
        }
        return true;
    }

    private static ListRides.StateFilter stateOf(Ride ride) {
        return switch (ride) {
            case Ride.Active ignored -> ListRides.StateFilter.ACTIVE;
            case Ride.Finished ignored -> ListRides.StateFilter.FINISHED;
        };
    }

    private static String sortKeyOf(Ride ride) {
        return RidesTable.rideSortKey(ride.startedAt(), ride.rideId().value());
    }
}
