package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.integration.LocalStack.DYNAMO;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndexDescription;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveDescription;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveStatus;

/** Creación de la tabla en local, también desde varias réplicas a la vez. */
class TableCreationTest {

    private static final int REPLICAS = 8;

    private final String name = "urbanmove-incidents-" + UUID.randomUUID();
    private final IncidentsTable table = new IncidentsTable(DYNAMO, name);

    @Test
    void manyReplicasAtOncePrepareTheSameTable() throws Exception {
        List<Future<?>> creations = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int replica = 0; replica < REPLICAS; replica++) {
                creations.add(executor.submit(table::createIfMissing));
            }
        }
        for (Future<?> creation : creations) {
            creation.get();
        }
        assertEquals(TimeToLiveStatus.ENABLED, expiration().timeToLiveStatus());
        assertEquals("expiresAt", expiration().attributeName());
    }

    @Test
    void theTableHasTheApprovedKeysAndIndexes() {
        table.createIfMissing();
        TableDescription description = DYNAMO.describeTable(request -> request.tableName(name)).table();
        assertEquals(BillingMode.PAY_PER_REQUEST, description.billingModeSummary().billingMode());
        assertEquals(List.of("pk"), namesOf(description.keySchema()));
        assertEquals(2, description.globalSecondaryIndexes().size());
        for (GlobalSecondaryIndexDescription index : description.globalSecondaryIndexes()) {
            assertEquals(List.of(index.indexName() + "pk", index.indexName() + "sk"), namesOf(index.keySchema()));
            assertEquals(ProjectionType.ALL, index.projection().projectionType());
        }
    }

    @Test
    void anExistingTableKeepsItsData() {
        table.createIfMissing();
        PersistencePorts ports = new TestTable(name).ports(Clock.systemUTC());
        Incident incident = open(new Queued(T0));
        ports.seed(incident);
        table.createIfMissing();
        assertEquals(incident, ports.stored(INCIDENT_ID));
    }

    private TimeToLiveDescription expiration() {
        return DYNAMO.describeTimeToLive(request -> request.tableName(name)).timeToLiveDescription();
    }

    private static List<String> namesOf(List<KeySchemaElement> keys) {
        return keys.stream().map(KeySchemaElement::attributeName).toList();
    }
}
