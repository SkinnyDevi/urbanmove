package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.requiredString;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.s;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.infrastructure.out.persistence.item.RideItems;
import com.urbanmove.rides.infrastructure.out.persistence.listing.RideListing;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto de lectura: lecturas consistentes por clave; las búsquedas, en `RideListing`. */
public final class DynamoRideReader implements RideReader {

    private final DynamoDbClient dynamo;
    private final String table;
    private final RideListing listing;

    public DynamoRideReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.listing = new RideListing(dynamo, table);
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
    public ListOutcome list(RideFilter filter, PageRequest page) {
        return listing.list(filter, page);
    }

    private Map<String, AttributeValue> consistentGet(String pk) {
        return dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(pk))))
                .item();
    }
}
