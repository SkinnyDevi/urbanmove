package com.urbanmove.reservations.infrastructure.health.probe;

import com.urbanmove.reservations.infrastructure.health.HealthCheck;
import com.urbanmove.reservations.infrastructure.health.ProbeResult;
import java.time.Duration;
import java.util.Objects;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

/** Comprobación crítica de que la tabla DynamoDB propia existe y está ACTIVE. */
public final class DynamoDbHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoDbHealthCheck(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public String name() {
        return "dynamodb";
    }

    @Override
    public boolean critical() {
        return true;
    }

    @Override
    public ProbeResult check() {
        try {
            TableStatus status = dynamo.describeTable(r -> r.tableName(table)
                    .overrideConfiguration(c -> c
                            .apiCallAttemptTimeout(PROBE_TIMEOUT)
                            .apiCallTimeout(PROBE_TIMEOUT)))
                    .table()
                    .tableStatus();
            if (status == TableStatus.ACTIVE) {
                return new ProbeResult.Up();
            }
            return new ProbeResult.Down("Unexpected table status: " + status);
        } catch (SdkException e) {
            String message = e.getMessage();
            return new ProbeResult.Down(
                    message == null || message.isBlank() ? e.getClass().getSimpleName() : message);
        }
    }
}
