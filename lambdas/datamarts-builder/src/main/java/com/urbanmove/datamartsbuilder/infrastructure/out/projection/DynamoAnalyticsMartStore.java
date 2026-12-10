package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Objects;

/** Adaptador DynamoDB para proyectar los 7 Data Marts y el resumen en urbanmove-analytics. */
public final class DynamoAnalyticsMartStore implements AnalyticsMartStore {

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DynamoAnalyticsMartStore(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public void saveDemand(DemandMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveFleet(FleetMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveMaintenance(MaintenanceMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveOperations(OperationsMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveRides(RidesMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveReservations(ReservationsMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveUsers(UsersMart mart) {
        Objects.requireNonNull(mart, "mart");
    }

    @Override
    public void saveSummary(SummarySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
    }

    @Override
    public void saveLatestPeriod(PeriodKey periodKey) {
        Objects.requireNonNull(periodKey, "periodKey");
    }
}
