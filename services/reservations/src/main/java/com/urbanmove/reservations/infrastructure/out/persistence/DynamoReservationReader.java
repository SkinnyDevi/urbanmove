package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.item.HoldItems;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import com.urbanmove.reservations.infrastructure.out.persistence.item.RideItems;
import com.urbanmove.reservations.infrastructure.out.persistence.listing.ReservationListing;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto de lectura: lecturas consistentes por clave; el listado, en `ReservationListing`. */
public final class DynamoReservationReader implements ReservationReader {

    public static final int DEFAULT_LIST_HISTORY_DAYS = 90;
    public static final int DEFAULT_MAX_ITEMS_EXAMINED = 500;
    public static final int DEFAULT_MAX_DAYS_VISITED = 14;

    private final DynamoDbClient dynamo;
    private final String table;
    private final ReservationListing listing;

    public DynamoReservationReader(DynamoDbClient dynamo, String table) {
        this(dynamo, table, DEFAULT_LIST_HISTORY_DAYS);
    }

    public DynamoReservationReader(DynamoDbClient dynamo, String table, int listHistoryDays) {
        this(dynamo, table, listHistoryDays, DEFAULT_MAX_ITEMS_EXAMINED, DEFAULT_MAX_DAYS_VISITED);
    }

    public DynamoReservationReader(
            DynamoDbClient dynamo, String table, int listHistoryDays, int maxItemsExamined, int maxDaysVisited) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.listing = new ReservationListing(dynamo, table, listHistoryDays, maxItemsExamined, maxDaysVisited);
    }

    @Override
    public Lookup<Reservation> findById(ReservationId reservationId) {
        return find(ReservationsTable.reservationKey(reservationId.value()), ReservationItems::fromItem);
    }

    @Override
    public VehicleHold findVehicleHold(VehicleId vehicleId) {
        Map<String, AttributeValue> item = consistentGet(ReservationsTable.vehicleHoldKey(vehicleId.value()));
        if (item == null || item.isEmpty()) {
            return new EmptyHold(vehicleId);
        }
        return HoldItems.vehicleHoldFromItem(vehicleId, item);
    }

    @Override
    public Lookup<UserHold> findUserHold(UserId userId) {
        return find(
                ReservationsTable.userHoldKey(userId.value()),
                item -> HoldItems.userHoldFromItem(userId, item));
    }

    @Override
    public Lookup<ActiveRideMarker> findActiveRide(VehicleId vehicleId) {
        return find(
                ReservationsTable.vehicleRideKey(vehicleId.value()),
                item -> RideItems.activeRideFromItem(vehicleId, item));
    }

    @Override
    public Lookup<EndedRideTombstone> findEndedRide(RideId rideId) {
        return find(
                ReservationsTable.rideEndedKey(rideId.value()),
                item -> RideItems.rideEndedFromItem(rideId, item));
    }

    @Override
    public ListOutcome list(ReservationFilter filter, PageRequest page, Instant now) {
        return listing.list(filter, page, now);
    }

    private <T> Lookup<T> find(String pk, Function<Map<String, AttributeValue>, T> fromItem) {
        Map<String, AttributeValue> item = consistentGet(pk);
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(fromItem.apply(item));
    }

    private Map<String, AttributeValue> consistentGet(String pk) {
        return dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(pk))))
                .item();
    }
}
