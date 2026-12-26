package com.urbanmove.history.infrastructure.dynamo;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;

/** Diseño y creación de la tabla DynamoDB de history (urbanmove-history). */
public final class HistoryTable {
    public static final String PK = "pk";
    public static final String SK = "sk";

    public static final String GSI_ZONE = "gsi_zone";
    public static final String GSI_ZONE_PK = "gsiZonePk";

    public static final String GSI_CORRELATION = "gsi_correlation";
    public static final String GSI_CORRELATION_PK = "gsiCorrelationPk";

    public static final String GSI_EVENT_TYPE = "gsi_event_type";
    public static final String GSI_EVENT_TYPE_PK = "gsiEventTypePk";

    private static final Logger log = LoggerFactory.getLogger(HistoryTable.class);
    private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);
    private static final DateTimeFormatter SK_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'").withZone(ZoneOffset.UTC);

    private HistoryTable() {
    }

    public static String processedPk(UUID eventId) {
        return "PROCESSED#" + eventId;
    }

    public static String processedSk() {
        return "META";
    }

    public static String eventsPk() {
        return "EVENTS";
    }

    public static String vehiclePk(VehicleId vehicleId) {
        return "VEHICLE#" + vehicleId.value();
    }

    public static String userPk(UserId userId) {
        return "USER#" + userId.value();
    }

    public static String eventSk(Instant timestamp, UUID eventId) {
        return SK_TIMESTAMP.format(timestamp) + "#" + eventId;
    }

    public static String fromSk(Instant from) {
        return SK_TIMESTAMP.format(from) + "#";
    }

    public static String toSk(Instant to) {
        return SK_TIMESTAMP.format(to) + "#~";
    }

    public static void createIfMissing(DynamoDbClient dynamo, String tableName) {
        try {
            dynamo.describeTable(request -> request.tableName(tableName)
                    .overrideConfiguration(config -> config.apiCallTimeout(SETUP_TIMEOUT)));
            return;
        } catch (ResourceNotFoundException notFound) {
        }

        try {
            dynamo.createTable(request -> request
                    .tableName(tableName)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(
                            attribute(PK),
                            attribute(SK),
                            attribute(GSI_ZONE_PK),
                            attribute(GSI_CORRELATION_PK),
                            attribute(GSI_EVENT_TYPE_PK))
                    .keySchema(
                            KeySchemaElement.builder().attributeName(PK).keyType(KeyType.HASH).build(),
                            KeySchemaElement.builder().attributeName(SK).keyType(KeyType.RANGE).build())
                    .globalSecondaryIndexes(
                            gsi(GSI_ZONE, GSI_ZONE_PK),
                            gsi(GSI_CORRELATION, GSI_CORRELATION_PK),
                            gsi(GSI_EVENT_TYPE, GSI_EVENT_TYPE_PK))
                    .overrideConfiguration(config -> config.apiCallTimeout(SETUP_TIMEOUT)));
        } catch (ResourceInUseException alreadyCreated) {
        }

        dynamo.waiter().waitUntilTableExists(request -> request.tableName(tableName));
        log.atInfo().addKeyValue("table", tableName).log("DynamoDB table created");
    }

    private static GlobalSecondaryIndex gsi(String indexName, String partitionAttr) {
        return GlobalSecondaryIndex.builder()
                .indexName(indexName)
                .keySchema(
                        KeySchemaElement.builder().attributeName(partitionAttr).keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName(SK).keyType(KeyType.RANGE).build())
                .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                .build();
    }

    private static AttributeDefinition attribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }
}
