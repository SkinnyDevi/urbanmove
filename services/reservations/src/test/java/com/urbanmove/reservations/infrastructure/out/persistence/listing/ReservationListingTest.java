package com.urbanmove.reservations.infrastructure.out.persistence.listing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Tests unitarios del listado: consulta por índice, presupuesto por página y avance del cursor. */
final class ReservationListingTest {

    private static final Instant NOW = Instant.parse("2026-11-15T14:00:00.000Z");
    private static final ReservationFilter EVERYTHING = filter(Set.of(), null, null);
    private static final ReservationFilter ONLY_ACTIVE = filter(Set.of(ReservationFilter.State.ACTIVE), null, null);
    private static final ReservationFilter OF_USER = filter(Set.of(), "usr-1", null);

    private final List<QueryRequest> queries = new ArrayList<>();

    @Test
    void eachIndexIsQueriedFromTheNewestOneItemBeyondThePage() {
        DynamoReservationReader reader = reader(Map.of());

        list(reader, OF_USER, 5, null);
        assertEquals("gsi2 gsi2pk = :user {:user=USER#usr-1} 6", describe(queries.getLast()));
        list(reader, OF_USER, 5, "2026-11-15T09:00:00.000Z#res-1");
        assertEquals(
                "gsi2 gsi2pk = :user AND gsi2sk < :before"
                        + " {:before=2026-11-15T09:00:00.000Z#res-1, :user=USER#usr-1} 6",
                describe(queries.getLast()));

        list(reader, ONLY_ACTIVE, 5, null);
        assertEquals(
                "gsi1 gsi1pk = :active AND gsi1sk > :lower"
                        + " {:active=ACTIVE_EXPIRATIONS, :lower=2026-11-15T14:00:00.000Z#~} 6",
                describe(queries.getLast()));
        list(reader, ONLY_ACTIVE, 5, "GSI1#2026-11-15T14:10:00.000Z#res-1");
        assertEquals(
                Map.of(
                        "pk", AttributeValue.fromS("RESERVATION#res-1"),
                        "gsi1pk", AttributeValue.fromS("ACTIVE_EXPIRATIONS"),
                        "gsi1sk", AttributeValue.fromS("2026-11-15T14:10:00.000Z#res-1")),
                queries.getLast().exclusiveStartKey());

        queries.clear();
        list(reader, EVERYTHING, 5, "2026-11-15T09:00:00.000Z#res-1");
        assertEquals(
                "gsi3 gsi3pk = :day AND gsi3sk < :before"
                        + " {:before=2026-11-15T09:00:00.000Z#res-1, :day=RESERVATIONS#2026-11-15} 6",
                describe(queries.getFirst()));
        assertEquals("gsi3 gsi3pk = :day {:day=RESERVATIONS#2026-11-14} 6", describe(queries.get(1)));
    }

    @Test
    void filtersThatDiscardItemsReadBiggerBatchesButNeverBeyondTheBudget() {
        DynamoReservationReader reader = reader(Map.of());
        list(reader, filter(Set.of(ReservationFilter.State.ACTIVE), "usr-1", null), 5, null);
        assertEquals(25, queries.getLast().limit());
        list(reader, filter(Set.of(ReservationFilter.State.ACTIVE), null, "tafira"), 5, null);
        assertEquals(25, queries.getLast().limit());
        list(reader, filter(Set.of(), "usr-1", "tafira"), 40, null);
        assertEquals(41, queries.getLast().limit());

        list(new DynamoReservationReader(dynamo(Map.of()), "t", 90, 10, 14), filter(Set.of(), "usr-1", "tafira"), 5, null);
        assertEquals(10, queries.getLast().limit());
    }

    @Test
    void cursorAdvancesOverDiscardedItemsWhenTheBudgetRunsOut() {
        List<Map<String, AttributeValue>> items = List.of(item("res-3", 50), item("res-2", 40), item("res-1", 30));
        DynamoReservationReader reader = new DynamoReservationReader(
                dynamo(Map.of("USER#usr-1", items)), "t", 90, 2, 14);

        ListReservations.Page page = list(reader, filter(Set.of(), "usr-1", "triana"), 5, null);
        assertEquals(List.of(), page.items());
        assertEquals(Optional.of(encoded("2026-11-15T13:40:00.000Z#res-2")), page.nextCursor());
    }

    @Test
    void fullPageFollowedByAnotherDayResumesAtThatDay() {
        DynamoReservationReader reader = reader(Map.of(
                "RESERVATIONS#2026-11-15", List.of(item("res-2", 50)),
                "RESERVATIONS#2026-11-14", List.of(item("res-1", 40 - 24 * 60))));

        ListReservations.Page page = list(reader, EVERYTHING, 1, null);
        assertEquals(List.of("res-2"), page.items().stream().map(r -> r.reservationId().value()).toList());
        assertEquals(Optional.of(encoded("DAY#2026-11-14")), page.nextCursor());
    }

    @Test
    void emptyDaysAreVisitedFourteenPerPageUpToNinetyDaysBack() {
        DynamoReservationReader reader = reader(Map.of());

        ListReservations.Page firstPage = list(reader, EVERYTHING, 5, null);
        assertEquals(14, queries.size());
        assertEquals(Optional.of(encoded("DAY#2026-11-01")), firstPage.nextCursor());

        queries.clear();
        assertEquals(Optional.empty(), list(reader, EVERYTHING, 5, "DAY#2026-08-18").nextCursor());
        assertEquals(1, queries.size(), "2026-08-18 is the oldest visible day");
        assertEquals(Optional.empty(), list(reader, EVERYTHING, 5, "DAY#2026-08-17").nextCursor());
        assertEquals(1, queries.size(), "Days out of the window are not queried");
    }

    @Test
    void activeCursorThatHasAlreadyExpiredEndsTheListingWithoutReading() {
        ListReservations.Page page = list(reader(Map.of()), ONLY_ACTIVE, 5, "GSI1#2026-11-15T14:00:00.000Z#res-1");
        assertEquals(new ListReservations.Page(List.of(), Optional.empty()), page);
        assertEquals(List.of(), queries);
    }

    @Test
    void cursorsOfAnotherIndexAreInvalid() {
        String creation = "2026-11-15T09:00:00.000Z#res-1";
        String expiration = "GSI1#2026-11-15T14:10:00.000Z#res-1";
        String day = "DAY#2026-11-14";
        assertInvalidCursor(OF_USER, expiration);
        assertInvalidCursor(OF_USER, day);
        assertInvalidCursor(ONLY_ACTIVE, creation);
        assertInvalidCursor(ONLY_ACTIVE, day);
        assertInvalidCursor(EVERYTHING, expiration);
        assertInvalidCursor(EVERYTHING, "DAY#2026-11-17");
        assertInvalidCursor(EVERYTHING, "2026-11-17T00:00:00.000Z#res-1");
        assertEquals(List.of(), queries);
    }

    private void assertInvalidCursor(ReservationFilter filter, String rawCursor) {
        assertInstanceOf(
                ReservationReader.ListOutcome.InvalidCursor.class,
                reader(Map.of()).list(filter, new PageRequest(5, Optional.of(encoded(rawCursor))), NOW));
    }

    private static ListReservations.Page list(
            DynamoReservationReader reader, ReservationFilter filter, int limit, String rawCursor) {
        PageRequest page = new PageRequest(limit, Optional.ofNullable(rawCursor).map(ReservationListingTest::encoded));
        return assertInstanceOf(ReservationReader.ListOutcome.Listed.class, reader.list(filter, page, NOW)).page();
    }

    private DynamoReservationReader reader(Map<String, List<Map<String, AttributeValue>>> partitions) {
        return new DynamoReservationReader(dynamo(partitions), "t");
    }

    /** Devuelve cada partición entera en una sola respuesta, hasta el límite pedido. */
    private DynamoDbClient dynamo(Map<String, List<Map<String, AttributeValue>>> partitions) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(), new Class<?>[] {DynamoDbClient.class}, (proxy, method, args) -> {
                    QueryRequest query = (QueryRequest) args[0];
                    queries.add(query);
                    List<Map<String, AttributeValue>> items = query.expressionAttributeValues().values().stream()
                            .flatMap(value -> partitions.getOrDefault(value.s(), List.of()).stream())
                            .toList();
                    if (items.size() <= query.limit()) {
                        return QueryResponse.builder().items(items).build();
                    }
                    List<Map<String, AttributeValue>> read = items.subList(0, query.limit());
                    return QueryResponse.builder().items(read).lastEvaluatedKey(read.getLast()).build();
                });
    }

    private static String describe(QueryRequest query) {
        Map<String, String> values = new TreeMap<>();
        query.expressionAttributeValues().forEach((name, value) -> values.put(name, value.s()));
        assertEquals(false, query.scanIndexForward());
        return query.indexName() + " " + query.keyConditionExpression() + " " + values + " " + query.limit();
    }

    private static Map<String, AttributeValue> item(String id, int minutesAfterOne) {
        Instant reservedAt = Instant.parse("2026-11-15T13:00:00.000Z").plusSeconds(minutesAfterOne * 60L);
        return ReservationItems.toItem(new ActiveReservation(
                new ReservationDetails(
                        new ReservationId(id), new VehicleId("veh-1"), VehicleType.BIKE, new UserId("usr-1"), new ZoneId("tafira"),
                        new ReservationWindow(reservedAt, reservedAt.plusSeconds(900)), UUID.randomUUID()),
                1L));
    }

    private static ReservationFilter filter(Set<ReservationFilter.State> states, String userId, String zoneId) {
        return new ReservationFilter(
                states,
                Optional.ofNullable(userId).map(UserId::new),
                Optional.empty(),
                Optional.ofNullable(zoneId).map(ZoneId::new));
    }

    private static String encoded(String rawCursor) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(rawCursor.getBytes(StandardCharsets.UTF_8));
    }
}
