package com.urbanmove.rides.infrastructure.out.persistence.listing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.infrastructure.out.persistence.item.RideItems;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

/** Recorrido de varias páginas de DynamoDB, que los tests de integración no llegan a producir. */
final class RideListingTest {

    private static final Map<String, AttributeValue> FIRST_KEY = Map.of("pk", AttributeValue.fromS("first"));
    private static final Map<String, AttributeValue> SECOND_KEY = Map.of("pk", AttributeValue.fromS("second"));
    /** Convertirlo a viaje falla, así que delata cualquier lectura de más. */
    private static final Map<String, AttributeValue> UNREADABLE = Map.of();

    @Test
    void queryStopsAsSoonAsItKnowsThereIsAnotherPage() {
        PagedDynamo dynamo = new PagedDynamo(List.of(
                new Page(List.of(item(5), item(4)), FIRST_KEY),
                new Page(List.of(item(3), UNREADABLE), SECOND_KEY)));

        ListRides.RidePage page = list(dynamo, Optional.of(new UserId("usr-0007")), 2);

        assertEquals(List.of(id(5), id(4)), idsOf(page));
        assertTrue(page.nextCursor().isPresent());
        assertEquals(List.of(Map.of(), FIRST_KEY), dynamo.startKeys);
    }

    @Test
    void queryReadsEveryPageWhenTheResultsDoNotFillOne() {
        PagedDynamo dynamo = threePages(item(3), item(2), item(1));

        ListRides.RidePage page = list(dynamo, Optional.of(new UserId("usr-0007")), 10);

        assertEquals(List.of(id(3), id(2), id(1)), idsOf(page));
        assertEquals(Optional.empty(), page.nextCursor());
        assertEquals(List.of(Map.of(), FIRST_KEY, SECOND_KEY), dynamo.startKeys);
    }

    @Test
    void scanReadsEveryPageAndThenSortsNewestFirst() {
        PagedDynamo dynamo = threePages(item(1), item(3), item(2));

        ListRides.RidePage page = list(dynamo, Optional.empty(), 2);

        assertEquals(List.of(id(3), id(2)), idsOf(page));
        assertTrue(page.nextCursor().isPresent());
        assertEquals(List.of(Map.of(), FIRST_KEY, SECOND_KEY), dynamo.startKeys);
    }

    private static PagedDynamo threePages(
            Map<String, AttributeValue> first,
            Map<String, AttributeValue> second,
            Map<String, AttributeValue> third) {
        return new PagedDynamo(List.of(
                new Page(List.of(first), FIRST_KEY),
                new Page(List.of(second), SECOND_KEY),
                new Page(List.of(third), Map.of())));
    }

    private static ListRides.RidePage list(PagedDynamo dynamo, Optional<UserId> userId, int limit) {
        var filter = new RideFilter(Set.of(), userId, Optional.empty(), Optional.empty(), Optional.empty());
        var outcome = new RideListing(dynamo, "rides").list(filter, new PageRequest(limit, Optional.empty()));
        return assertInstanceOf(RideReader.ListOutcome.Listed.class, outcome).page();
    }

    private static RideId id(int minute) {
        return new RideId("ride-" + minute);
    }

    private static List<RideId> idsOf(ListRides.RidePage page) {
        return page.items().stream().map(Ride::rideId).toList();
    }

    private static Map<String, AttributeValue> item(int minute) {
        return RideItems.toItem(ActiveRide.start(new RideDetails(
                id(minute),
                new VehicleId("veh-0042"),
                VehicleType.BIKE,
                new UserId("usr-0007"),
                Optional.empty(),
                new ZoneId("tafira"),
                Instant.parse("2026-11-15T09:00:00Z").plusSeconds(60L * minute))).ride());
    }

    private record Page(List<Map<String, AttributeValue>> items, Map<String, AttributeValue> lastKey) {}

    private static final class PagedDynamo implements DynamoDbClient {

        private final List<Page> pages;
        private final List<Map<String, AttributeValue>> startKeys = new ArrayList<>();

        private PagedDynamo(List<Page> pages) {
            this.pages = pages;
        }

        private Page next(Map<String, AttributeValue> startKey) {
            startKeys.add(startKey);
            return pages.get(startKeys.size() - 1);
        }

        @Override
        public QueryResponse query(QueryRequest request) {
            Page page = next(request.exclusiveStartKey());
            return QueryResponse.builder().items(page.items()).lastEvaluatedKey(page.lastKey()).build();
        }

        @Override
        public ScanResponse scan(ScanRequest request) {
            Page page = next(request.exclusiveStartKey());
            return ScanResponse.builder().items(page.items()).lastEvaluatedKey(page.lastKey()).build();
        }

        @Override
        public String serviceName() {
            return "dynamodb";
        }

        @Override
        public void close() {}
    }
}
