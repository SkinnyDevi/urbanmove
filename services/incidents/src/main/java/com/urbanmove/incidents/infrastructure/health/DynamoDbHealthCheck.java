package com.urbanmove.incidents.infrastructure.health;

import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

/** La tabla propia existe y está activa. */
public record DynamoDbHealthCheck(DynamoDbClient dynamo, String table) implements HealthCheck {

    @Override
    public String name() {
        return "dynamodb";
    }

    @Override
    public boolean critical() {
        return true;
    }

    @Override
    public ProbeResult probe(UUID correlationId) {
        TableStatus status = dynamo.describeTable(request -> request.tableName(table)).table().tableStatus();
        return status == TableStatus.ACTIVE
                ? new ProbeResult.Up()
                : new ProbeResult.Down("table is " + status);
    }
}
