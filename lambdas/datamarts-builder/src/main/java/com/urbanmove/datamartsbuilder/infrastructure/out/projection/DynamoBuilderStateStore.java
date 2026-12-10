package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Objects;

/** Adaptador DynamoDB para estado auxiliar de vehículos, reservas, órdenes y roles. */
public final class DynamoBuilderStateStore implements BuilderStateStore {

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DynamoBuilderStateStore(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId) {
        Objects.requireNonNull(vehicleId, "vehicleId");
        return new Lookup.NotFound<>();
    }

    @Override
    public void saveVehicle(VehicleTracker tracker) {
        Objects.requireNonNull(tracker, "tracker");
    }

    @Override
    public Lookup<ReservationRecord> loadReservation(String reservationId) {
        Objects.requireNonNull(reservationId, "reservationId");
        return new Lookup.NotFound<>();
    }

    @Override
    public void saveReservation(ReservationRecord reservation) {
        Objects.requireNonNull(reservation, "reservation");
    }

    @Override
    public Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId) {
        Objects.requireNonNull(relocationOrderId, "relocationOrderId");
        return new Lookup.NotFound<>();
    }

    @Override
    public void saveRelocationOrder(RelocationOrderRecord order) {
        Objects.requireNonNull(order, "order");
    }

    @Override
    public Lookup<UserRoleState> loadUserRole(UserId userId) {
        Objects.requireNonNull(userId, "userId");
        return new Lookup.NotFound<>();
    }

    @Override
    public void saveUserRole(UserRoleState userRoleState) {
        Objects.requireNonNull(userRoleState, "userRoleState");
    }
}
