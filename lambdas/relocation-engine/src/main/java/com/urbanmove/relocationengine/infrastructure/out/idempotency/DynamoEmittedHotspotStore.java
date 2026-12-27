package com.urbanmove.relocationengine.infrastructure.out.idempotency;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.relocationengine.architecture.ports.out.idempotency.EmittedHotspotStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;

/** DynamoDB idempotency store guarding emitted hotspots via conditional {@code PutItem}. */
public final class DynamoEmittedHotspotStore implements EmittedHotspotStore {

    private static final Logger log = LoggerFactory.getLogger(DynamoEmittedHotspotStore.class);
    private static final String PK_PREFIX = "RELOCATION_EMITTED#";
    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDbClient;
    private final String tableName;
    private final int dedupTtlDays;
    private final Clock clock;

    public DynamoEmittedHotspotStore(
            DynamoDbClient dynamoDbClient,
            String tableName,
            int dedupTtlDays,
            Clock clock) {
        this.dynamoDbClient = Objects.requireNonNull(dynamoDbClient, "dynamoDbClient");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        if (dedupTtlDays < 1)
            throw new IllegalArgumentException("dedupTtlDays must be >= 1");
        this.dedupTtlDays = dedupTtlDays;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean tryClaim(
            Instant hourStart,
            ZoneId zoneId,
            VehicleType vehicleType,
            RelocationStrategyType strategy,
            String correlationId) {
        Objects.requireNonNull(hourStart, "hourStart");
        Objects.requireNonNull(zoneId, "zoneId");
        Objects.requireNonNull(vehicleType, "vehicleType");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(correlationId, "correlationId");

        Instant emittedAt = clock.instant();
        String formattedHour = UTC_ISO_MILLIS.format(hourStart);
        String sortKey = "ZONE#" + zoneId.value() + "#TYPE#" + vehicleType.name() + "#" + strategy.name();
        long expiresAtEpoch = emittedAt.plus(Duration.ofDays(dedupTtlDays)).getEpochSecond();

        Map<String, AttributeValue> item = Map.of(
                "pk", AttributeValue.fromS(PK_PREFIX + formattedHour),
                "sk", AttributeValue.fromS(sortKey),
                "hourStart", AttributeValue.fromS(formattedHour),
                "zoneId", AttributeValue.fromS(zoneId.value()),
                "vehicleType", AttributeValue.fromS(vehicleType.name()),
                "strategy", AttributeValue.fromS(strategy.name()),
                "correlationId", AttributeValue.fromS(correlationId),
                "emittedAt", AttributeValue.fromS(UTC_ISO_MILLIS.format(emittedAt)),
                "expiresAt", AttributeValue.fromN(Long.toString(expiresAtEpoch)));

        PutItemRequest request = PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();

        try {
            dynamoDbClient.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException duplicateException) {
            log.atInfo()
                    .addKeyValue("correlationId", correlationId)
                    .addKeyValue("hourStart", formattedHour)
                    .addKeyValue("zoneId", zoneId.value())
                    .addKeyValue("vehicleType", vehicleType.name())
                    .addKeyValue("strategy", strategy.name())
                    .log("Duplicate hotspot proposal ignored");
            return false;
        } catch (SdkException sdkException) {
            throw new StorageUnavailableException(
                    "DynamoDB putItem failed claiming hotspot for zone " + zoneId.value(), sdkException);
        }
    }
}
