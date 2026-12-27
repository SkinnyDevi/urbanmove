package com.urbanmove.reservations.infrastructure.out.persistence;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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

/** Diseño de claves, índices (`gsi1`, `gsi2`, `gsi3`), formateo UTC fijo y creación local de `urbanmove-reservations`. */
public final class ReservationsTable {

    public static final String TABLE_NAME = "urbanmove-reservations";
    public static final String PK = "pk";
    public static final String GSI1 = "gsi1";
    public static final String GSI1_PK = "gsi1pk";
    public static final String GSI1_SK = "gsi1sk";
    public static final String GSI2 = "gsi2";
    public static final String GSI2_PK = "gsi2pk";
    public static final String GSI2_SK = "gsi2sk";
    public static final String GSI3 = "gsi3";
    public static final String GSI3_PK = "gsi3pk";
    public static final String GSI3_SK = "gsi3sk";
    public static final String EXPIRES_AT = "expiresAt";
    public static final String HOLD_EXPIRES_AT = "holdExpiresAt";

    public static final String ACTIVE_EXPIRATIONS_PARTITION = "ACTIVE_EXPIRATIONS";
    public static final String BROKEN_HOLDS_PARTITION = "BROKEN_HOLDS";
    public static final String OUTBOX_PARTITION = "OUTBOX";
    public static final String RESERVATION_PREFIX = "RESERVATION#";
    public static final String DAILY_RESERVATIONS_PREFIX = "RESERVATIONS#";

    private static final DateTimeFormatter FIXED_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final Logger log = LoggerFactory.getLogger(ReservationsTable.class);
    private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);

    private ReservationsTable() {
    }

    public static String timestamp(Instant instant) {
        return FIXED_UTC.format(instant);
    }

    public static String reservationKey(String reservationId) {
        return RESERVATION_PREFIX + reservationId;
    }

    public static String vehicleHoldKey(String vehicleId) {
        return "VEHICLE#" + vehicleId + "#HOLD";
    }

    public static String userHoldKey(String userId) {
        return "USER#" + userId + "#HOLD";
    }

    public static String vehicleRideKey(String vehicleId) {
        return "VEHICLE#" + vehicleId + "#RIDE";
    }

    public static String rideEndedKey(String rideId) {
        return "RIDE_ENDED#" + rideId;
    }

    public static String idempotencyKey(String key) {
        return "IDEMPOTENCY#" + key;
    }

    public static String outboxKey(String eventId) {
        return "OUTBOX#" + eventId;
    }

    public static String processedKey(String eventId) {
        return "PROCESSED#" + eventId;
    }

    public static String userPartition(String userId) {
        return "USER#" + userId;
    }

    public static String activeExpirationSortKey(Instant holdExpiresAt, String reservationId) {
        return timestamp(holdExpiresAt) + "#" + reservationId;
    }

    public static String activeExpirationUpperBound(Instant upToInclusive) {
        return timestamp(upToInclusive) + "#~";
    }

    public static String userReservationSortKey(Instant reservedAt, String reservationId) {
        return timestamp(reservedAt) + "#" + reservationId;
    }

    public static String dailyReservationsPartition(Instant reservedAt) {
        return DAILY_RESERVATIONS_PREFIX + UTC_DATE.format(reservedAt);
    }

    public static String dailyReservationsPartition(LocalDate utcDate) {
        return DAILY_RESERVATIONS_PREFIX + utcDate;
    }

    public static String dailyReservationSortKey(Instant reservedAt, String reservationId) {
        return userReservationSortKey(reservedAt, reservationId);
    }

    public static void createIfMissing(DynamoDbClient dynamo, String tableName) {
        try {
            dynamo.describeTable(r -> r.tableName(tableName)
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
            return;
        } catch (ResourceNotFoundException notFound) {
            // La tabla todavía no existe; se crea a continuación.
        }
        try {
            dynamo.createTable(r -> r
                    .tableName(tableName)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(
                            attribute(PK),
                            attribute(GSI1_PK),
                            attribute(GSI1_SK),
                            attribute(GSI2_PK),
                            attribute(GSI2_SK),
                            attribute(GSI3_PK),
                            attribute(GSI3_SK))
                    .keySchema(KeySchemaElement.builder().attributeName(PK).keyType(KeyType.HASH).build())
                    .globalSecondaryIndexes(
                            GlobalSecondaryIndex.builder()
                                    .indexName(GSI1)
                                    .keySchema(
                                            KeySchemaElement.builder().attributeName(GSI1_PK).keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName(GSI1_SK).keyType(KeyType.RANGE).build())
                                    .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                                    .build(),
                            GlobalSecondaryIndex.builder()
                                    .indexName(GSI2)
                                    .keySchema(
                                            KeySchemaElement.builder().attributeName(GSI2_PK).keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName(GSI2_SK).keyType(KeyType.RANGE).build())
                                    .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                                    .build(),
                            GlobalSecondaryIndex.builder()
                                    .indexName(GSI3)
                                    .keySchema(
                                            KeySchemaElement.builder().attributeName(GSI3_PK).keyType(KeyType.HASH).build(),
                                            KeySchemaElement.builder().attributeName(GSI3_SK).keyType(KeyType.RANGE).build())
                                    .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                                    .build())
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
        } catch (ResourceInUseException alreadyCreated) {
            // Otra réplica la creó concurrentemente.
        }
        dynamo.waiter().waitUntilTableExists(r -> r.tableName(tableName));
        dynamo.updateTimeToLive(r -> r.tableName(tableName)
                .timeToLiveSpecification(t -> t.attributeName(EXPIRES_AT).enabled(true)));
        log.atInfo().addKeyValue("table", tableName).log("DynamoDB table created");
    }

    private static AttributeDefinition attribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }
}
