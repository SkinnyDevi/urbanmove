package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;
import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Adaptador DynamoDB para estado auxiliar de vehículos, reservas, órdenes y roles. */
public final class DynamoBuilderStateStore implements BuilderStateStore {

    private static final String STATE_SK = "STATE";

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DynamoBuilderStateStore(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId) {
        Objects.requireNonNull(vehicleId, "vehicleId");
        Map<String, AttributeValue> item = getItem(AnalyticsTable.VEHICLE_STATE_PREFIX + vehicleId.value());
        if (item == null) {
            return new Lookup.NotFound<>();
        }
        VehicleType vehicleType = VehicleType.valueOf(item.get("vehicleType").s());
        VehicleState state = VehicleState.valueOf(item.get("state").s());
        ZoneRef zoneRef = item.containsKey("zoneId") && item.get("zoneId").s() != null
                ? new ZoneId(item.get("zoneId").s())
                : ZoneRef.NONE;
        boolean batteryLowPending = Boolean.TRUE.equals(item.get("batteryLowPending").bool());
        Instant withdrawnAt = item.containsKey("withdrawnAt") ? Instant.parse(item.get("withdrawnAt").s()) : null;
        Instant updatedAt = Instant.parse(item.get("updatedAt").s());
        return new Lookup.Found<>(new VehicleTracker(
                vehicleId, vehicleType, state, zoneRef, batteryLowPending, withdrawnAt, updatedAt));
    }

    @Override
    public void saveVehicle(VehicleTracker tracker) {
        Objects.requireNonNull(tracker, "tracker");
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, AttributeValue.fromS(
                AnalyticsTable.VEHICLE_STATE_PREFIX + tracker.vehicleId().value()));
        item.put(AnalyticsTable.SK, AttributeValue.fromS(STATE_SK));
        item.put("vehicleId", AttributeValue.fromS(tracker.vehicleId().value()));
        item.put("vehicleType", AttributeValue.fromS(tracker.vehicleType().name()));
        item.put("state", AttributeValue.fromS(tracker.state().name()));
        if (tracker.lastKnownZone().isPresent()) {
            item.put("zoneId", AttributeValue.fromS(tracker.lastKnownZone().asNullableValue()));
        }
        item.put("batteryLowPending", AttributeValue.fromBool(tracker.batteryLowPending()));
        if (tracker.withdrawnAt() != null) {
            item.put("withdrawnAt", AttributeValue.fromS(tracker.withdrawnAt().toString()));
        }
        item.put("updatedAt", AttributeValue.fromS(tracker.updatedAt().toString()));
        putItem(item);
    }

    @Override
    public Lookup<ReservationRecord> loadReservation(String reservationId) {
        Objects.requireNonNull(reservationId, "reservationId");
        Map<String, AttributeValue> item = getItem(AnalyticsTable.RES_STATE_PREFIX + reservationId);
        if (item == null) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new ReservationRecord(
                reservationId,
                new UserId(item.get("userId").s()),
                new VehicleId(item.get("vehicleId").s()),
                VehicleType.valueOf(item.get("vehicleType").s()),
                new ZoneId(item.get("zoneId").s()),
                Instant.parse(item.get("reservedAt").s())));
    }

    @Override
    public void saveReservation(ReservationRecord reservation) {
        Objects.requireNonNull(reservation, "reservation");
        Map<String, AttributeValue> item = Map.of(
                AnalyticsTable.PK, AttributeValue.fromS(
                        AnalyticsTable.RES_STATE_PREFIX + reservation.reservationId()),
                AnalyticsTable.SK, AttributeValue.fromS(STATE_SK),
                "reservationId", AttributeValue.fromS(reservation.reservationId()),
                "userId", AttributeValue.fromS(reservation.userId().value()),
                "vehicleId", AttributeValue.fromS(reservation.vehicleId().value()),
                "vehicleType", AttributeValue.fromS(reservation.vehicleType().name()),
                "zoneId", AttributeValue.fromS(reservation.zoneId().value()),
                "reservedAt", AttributeValue.fromS(reservation.reservedAt().toString()));
        putItem(item);
    }

    @Override
    public Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId) {
        Objects.requireNonNull(relocationOrderId, "relocationOrderId");
        Map<String, AttributeValue> item = getItem(AnalyticsTable.REL_ORDER_PREFIX + relocationOrderId);
        if (item == null) {
            return new Lookup.NotFound<>();
        }
        Instant targetAt = item.containsKey("targetCompletionAt")
                ? Instant.parse(item.get("targetCompletionAt").s())
                : null;
        return new Lookup.Found<>(new RelocationOrderRecord(
                relocationOrderId,
                new ZoneId(item.get("sourceZoneId").s()),
                new ZoneId(item.get("targetZoneId").s()),
                VehicleType.valueOf(item.get("vehicleType").s()),
                RelocationStrategy.valueOf(item.get("strategy").s()),
                Integer.parseInt(item.get("quantity").n()),
                Instant.parse(item.get("createdAt").s()),
                targetAt));
    }

    @Override
    public void saveRelocationOrder(RelocationOrderRecord order) {
        Objects.requireNonNull(order, "order");
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, AttributeValue.fromS(
                AnalyticsTable.REL_ORDER_PREFIX + order.relocationOrderId()));
        item.put(AnalyticsTable.SK, AttributeValue.fromS(STATE_SK));
        item.put("relocationOrderId", AttributeValue.fromS(order.relocationOrderId()));
        item.put("sourceZoneId", AttributeValue.fromS(order.sourceZoneId().value()));
        item.put("targetZoneId", AttributeValue.fromS(order.targetZoneId().value()));
        item.put("vehicleType", AttributeValue.fromS(order.vehicleType().name()));
        item.put("strategy", AttributeValue.fromS(order.strategy().name()));
        item.put("quantity", AttributeValue.fromN(Integer.toString(order.quantity())));
        item.put("createdAt", AttributeValue.fromS(order.createdAt().toString()));
        if (order.targetCompletionAt() != null) {
            item.put("targetCompletionAt", AttributeValue.fromS(order.targetCompletionAt().toString()));
        }
        putItem(item);
    }

    @Override
    public Lookup<UserRoleState> loadUserRole(UserId userId) {
        Objects.requireNonNull(userId, "userId");
        Map<String, AttributeValue> item = getItem(AnalyticsTable.USER_ROLE_PREFIX + userId.value());
        if (item == null) {
            return new Lookup.NotFound<>();
        }
        UserRole role = switch (UserRole.parse(item.get("role").s())) {
            case ParseResult.Valid<UserRole> v -> v.value();
            case ParseResult.Invalid<UserRole> inv -> UserRole.USER;
        };
        return new Lookup.Found<>(new UserRoleState(
                userId, role, Instant.parse(item.get("registeredAt").s())));
    }

    @Override
    public void saveUserRole(UserRoleState userRoleState) {
        Objects.requireNonNull(userRoleState, "userRoleState");
        Map<String, AttributeValue> item = Map.of(
                AnalyticsTable.PK, AttributeValue.fromS(
                        AnalyticsTable.USER_ROLE_PREFIX + userRoleState.userId().value()),
                AnalyticsTable.SK, AttributeValue.fromS(STATE_SK),
                "userId", AttributeValue.fromS(userRoleState.userId().value()),
                "role", AttributeValue.fromS(userRoleState.role().wireValue()),
                "registeredAt", AttributeValue.fromS(userRoleState.registeredAt().toString()));
        putItem(item);
    }

    private Map<String, AttributeValue> getItem(String pk) {
        try {
            GetItemResponse response = dynamoDb.getItem(GetItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of(
                            AnalyticsTable.PK, AttributeValue.fromS(pk),
                            AnalyticsTable.SK, AttributeValue.fromS(STATE_SK)))
                    .build());
            return response.hasItem() && !response.item().isEmpty() ? response.item() : null;
        } catch (SdkException e) {
            throw new StorageUnavailableException("DynamoDB getItem failed for pk " + pk, e);
        }
    }

    private void putItem(Map<String, AttributeValue> item) {
        try {
            dynamoDb.putItem(PutItemRequest.builder().tableName(tableName).item(item).build());
        } catch (SdkException e) {
            throw new StorageUnavailableException("DynamoDB putItem failed on table " + tableName, e);
        }
    }
}
