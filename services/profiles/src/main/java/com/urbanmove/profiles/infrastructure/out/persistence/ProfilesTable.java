package com.urbanmove.profiles.infrastructure.out.persistence;

import com.urbanmove.profiles.architecture.model.profile.UserId;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/** Diseño y creación local de la tabla DynamoDB urbanmove-profiles (ADR-001 y ADR-005). */
public final class ProfilesTable {

    public static final String PK = "pk";
    public static final String EXPIRES_AT = "expiresAt";
    public static final Duration PROCESSED_EVENTS_TTL = Duration.ofDays(30);

    private static final Logger log = LoggerFactory.getLogger(ProfilesTable.class);
    private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);

    private ProfilesTable() {
    }

    public static String profileKey(UserId userId) {
        return "PROFILE#" + userId.value();
    }

    public static String processedKey(UUID eventId) {
        return "PROCESSED#" + eventId;
    }

    public static void createIfMissing(DynamoDbClient dynamo, String tableName) {
        Objects.requireNonNull(dynamo, "dynamo");
        Objects.requireNonNull(tableName, "tableName");
        try {
            dynamo.describeTable(r -> r.tableName(tableName)
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
            return;
        } catch (ResourceNotFoundException notFound) {
            // La tabla aún no existe; se crea a continuación.
        }
        try {
            dynamo.createTable(r -> r
                    .tableName(tableName)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(AttributeDefinition.builder()
                            .attributeName(PK)
                            .attributeType(ScalarAttributeType.S)
                            .build())
                    .keySchema(KeySchemaElement.builder()
                            .attributeName(PK)
                            .keyType(KeyType.HASH)
                            .build())
                    .overrideConfiguration(c -> c.apiCallTimeout(SETUP_TIMEOUT)));
        } catch (ResourceInUseException alreadyCreated) {
            // Otra instancia la creó en paralelo.
        }
        dynamo.waiter().waitUntilTableExists(r -> r.tableName(tableName));
        dynamo.updateTimeToLive(r -> r.tableName(tableName)
                .timeToLiveSpecification(t -> t.attributeName(EXPIRES_AT).enabled(true)));
        log.atInfo().addKeyValue("table", tableName).log("DynamoDB table created");
    }
}
