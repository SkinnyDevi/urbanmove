package com.urbanmove.identity.infrastructure.out.persistence;

import com.urbanmove.identity.architecture.model.account.UserId;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/** Diseño de claves, índices y creación local de la tabla DynamoDB `urbanmove-identity`. */
public final class IdentityTable {

    public static final String TABLE_NAME = "urbanmove-identity";
    public static final String PK = "pk";
    public static final String GSI1 = "gsi1";
    public static final String GSI1_PK = "gsi1pk";
    public static final String GSI1_SK = "gsi1sk";
    public static final String EXPIRES_AT = "expiresAt";

    public static final String STATUS_ACTIVE = "STATUS#ACTIVE";
    public static final String STATUS_DELETED = "STATUS#DELETED";
    public static final String OUTBOX_PARTITION = "OUTBOX";
    public static final String ACTIVE_ADMINS_KEY = "META#ACTIVE_ADMINS";
    public static final String ACTIVE_ADMIN_COUNT = "activeAdminCount";

    private static final Logger log = LoggerFactory.getLogger(IdentityTable.class);
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);

    private IdentityTable() {
    }

    public static String timestamp(Instant instant) {
        return TIMESTAMP.format(instant);
    }

    public static String userKey(String userId) {
        return "USER#" + userId;
    }

    public static String emailKey(String email) {
        return "EMAIL#" + email;
    }

    public static String idempotencyKey(String key) {
        return "IDEMPOTENCY#" + key;
    }

    public static String outboxKey(String eventId) {
        return "OUTBOX#" + eventId;
    }

    public static String userSortKey(Instant createdAt, UserId userId) {
        return timestamp(createdAt) + "#" + userId.value();
    }

    /** Distingue, tras una condición fallida, una cuenta que no existe de una modificada a la vez. */
    public static boolean userExists(DynamoDbClient dynamo, String tableName, UserId userId) {
        return !dynamo.getItem(r -> r.tableName(tableName)
                        .consistentRead(true)
                        .key(Map.of(PK, AttributeValue.fromS(userKey(userId.value())))))
                .item()
                .isEmpty();
    }

    public static void createIfMissing(DynamoDbClient dynamo, String tableName) {
        try {
            dynamo.describeTable(r -> r.tableName(tableName)
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
            return;
        } catch (ResourceNotFoundException _) {
            // La tabla todavía no existe; se crea a continuación.
        }
        try {
            dynamo.createTable(r -> r
                    .tableName(tableName)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(
                            attribute(PK), attribute(GSI1_PK), attribute(GSI1_SK))
                    .keySchema(KeySchemaElement.builder().attributeName(PK).keyType(KeyType.HASH).build())
                    .globalSecondaryIndexes(GlobalSecondaryIndex.builder()
                            .indexName(GSI1)
                            .keySchema(
                                    KeySchemaElement.builder().attributeName(GSI1_PK).keyType(KeyType.HASH).build(),
                                    KeySchemaElement.builder().attributeName(GSI1_SK).keyType(KeyType.RANGE).build())
                            .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                            .build())
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
        } catch (ResourceInUseException _) {
            // Otra instancia la creó concurrentemente.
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
