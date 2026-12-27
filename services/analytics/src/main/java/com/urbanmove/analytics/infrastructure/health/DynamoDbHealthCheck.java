package com.urbanmove.analytics.infrastructure.health;

import java.time.Duration;
import java.util.Objects;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

/** Comprobación crítica de que la tabla DynamoDB del servicio existe y está ACTIVE. */
public final class DynamoDbHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final DynamoDbClient dynamo;
    private final String tableName;

    public DynamoDbHealthCheck(DynamoDbClient dynamo, String tableName) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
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
            TableStatus status = dynamo.describeTable(request -> request.tableName(tableName)
                            .overrideConfiguration(config -> config
                                    .apiCallAttemptTimeout(PROBE_TIMEOUT)
                                    .apiCallTimeout(PROBE_TIMEOUT)))
                    .table()
                    .tableStatus();
            if (status == TableStatus.ACTIVE)
                return new ProbeResult.Up();
            return new ProbeResult.Down("Unexpected table status: " + status);
        } catch (SdkException exception) {
            String message = exception.getMessage();
            return new ProbeResult.Down(
                    message == null || message.isBlank() ? exception.getClass().getSimpleName() : message);
        }
    }
}
