package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import java.time.Duration;
import java.util.Objects;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.retries.api.BackoffStrategy;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveStatus;

/** Tabla `urbanmove-incidents` y su creación en local; en AWS la crea Terraform. */
public final class IncidentsTable {

    public static final String DEFAULT_NAME = "urbanmove-incidents";

    private static final Logger log = LoggerFactory.getLogger(IncidentsTable.class);
    private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(500);

    private final DynamoDbClient dynamo;
    private final String table;

    public IncidentsTable(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    /** Se puede llamar a la vez desde varias réplicas y repetir si una anterior se quedó a medias. */
    public void createIfMissing() {
        create();
        waitUntilActive();
        enableExpiration();
    }

    private void create() {
        try {
            dynamo.createTable(request -> request
                    .tableName(table)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(keyAttributes().map(IncidentsTable::definition).toList())
                    .keySchema(key(Attribute.PK, KeyType.HASH))
                    .globalSecondaryIndexes(Stream.of(SecondaryIndex.values()).map(IncidentsTable::index).toList())
                    .overrideConfiguration(timeouts -> timeouts.apiCallTimeout(SETUP_TIMEOUT)));
            log.atInfo().addKeyValue("table", table).log("DynamoDB table created");
        } catch (ResourceInUseException alreadyCreated) {
            log.atInfo().addKeyValue("table", table).log("DynamoDB table already exists");
        }
    }

    private void waitUntilActive() {
        try (var waiter = dynamo.waiter()) {
            waiter.waitUntilTableExists(request -> request.tableName(table), polling -> polling
                    .waitTimeout(SETUP_TIMEOUT)
                    .maxAttempts(Math.toIntExact(SETUP_TIMEOUT.dividedBy(POLL_INTERVAL)))
                    .backoffStrategyV2(BackoffStrategy.fixedDelay(POLL_INTERVAL)));
        }
    }

    /** DynamoDB rechaza activar dos veces la caducidad, así que solo importa que al final esté activa. */
    private void enableExpiration() {
        if (isExpirationEnabled()) {
            return;
        }
        try {
            dynamo.updateTimeToLive(request -> request.tableName(table).timeToLiveSpecification(
                    expiration -> expiration.attributeName(Attribute.EXPIRES_AT.attributeName()).enabled(true)));
        } catch (DynamoDbException rejected) {
            if (!isExpirationEnabled()) {
                throw rejected;
            }
        }
    }

    private boolean isExpirationEnabled() {
        TimeToLiveStatus status = dynamo.describeTimeToLive(request -> request.tableName(table))
                .timeToLiveDescription()
                .timeToLiveStatus();
        return status == TimeToLiveStatus.ENABLED || status == TimeToLiveStatus.ENABLING;
    }

    private static Stream<Attribute> keyAttributes() {
        Stream<Attribute> indexKeys = Stream.of(SecondaryIndex.values())
                .flatMap(index -> Stream.of(index.partitionKey(), index.sortKey()));
        return Stream.concat(Stream.of(Attribute.PK), indexKeys);
    }

    private static AttributeDefinition definition(Attribute attribute) {
        return AttributeDefinition.builder()
                .attributeName(attribute.attributeName())
                .attributeType(ScalarAttributeType.S)
                .build();
    }

    private static KeySchemaElement key(Attribute attribute, KeyType type) {
        return KeySchemaElement.builder().attributeName(attribute.attributeName()).keyType(type).build();
    }

    private static GlobalSecondaryIndex index(SecondaryIndex index) {
        return GlobalSecondaryIndex.builder()
                .indexName(index.indexName())
                .keySchema(key(index.partitionKey(), KeyType.HASH), key(index.sortKey(), KeyType.RANGE))
                .projection(projection -> projection.projectionType(ProjectionType.ALL))
                .build();
    }

    /** Índices secundarios de la tabla y sus atributos de clave. */
    enum SecondaryIndex {

        GSI1("gsi1", Attribute.GSI1_PK, Attribute.GSI1_SK),
        GSI2("gsi2", Attribute.GSI2_PK, Attribute.GSI2_SK);

        private final String indexName;
        private final Attribute partitionKey;
        private final Attribute sortKey;

        SecondaryIndex(String indexName, Attribute partitionKey, Attribute sortKey) {
            this.indexName = indexName;
            this.partitionKey = partitionKey;
            this.sortKey = sortKey;
        }

        String indexName() {
            return indexName;
        }

        Attribute partitionKey() {
            return partitionKey;
        }

        Attribute sortKey() {
            return sortKey;
        }
    }
}
