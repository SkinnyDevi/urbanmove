package com.urbanmove.incidents.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.CreateTableResponse;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.DescribeTimeToLiveRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTimeToLiveResponse;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveStatus;
import software.amazon.awssdk.services.dynamodb.model.UpdateTimeToLiveRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateTimeToLiveResponse;
import software.amazon.awssdk.services.dynamodb.waiters.DynamoDbWaiter;

/** Activación de la caducidad cuando otra réplica prepara la misma tabla. */
class IncidentsTableTest {

    @Test
    void anExpirationEnabledByAnotherReplicaIsAccepted() {
        FakeTableSetup dynamo = new FakeTableSetup(TimeToLiveStatus.DISABLED, TimeToLiveStatus.ENABLING);
        assertDoesNotThrow(() -> new IncidentsTable(dynamo, "incidents").createIfMissing());
        assertEquals(1, dynamo.updates);
    }

    @Test
    void anExpirationAlreadyEnabledIsNotEnabledAgain() {
        FakeTableSetup dynamo = new FakeTableSetup(TimeToLiveStatus.ENABLED);
        new IncidentsTable(dynamo, "incidents").createIfMissing();
        assertEquals(0, dynamo.updates);
    }

    @Test
    void anExpirationThatStaysDisabledIsAnError() {
        FakeTableSetup dynamo = new FakeTableSetup(TimeToLiveStatus.DISABLED, TimeToLiveStatus.DISABLED);
        IncidentsTable table = new IncidentsTable(dynamo, "incidents");
        assertSame(FakeTableSetup.REJECTED, assertThrows(RuntimeException.class, table::createIfMissing));
    }

    /** Tabla que otra réplica ya creó y cuya caducidad no se deja activar otra vez. */
    private static final class FakeTableSetup implements DynamoDbClient {

        static final RuntimeException REJECTED =
                DynamoDbException.builder().message("TimeToLive is already enabled").build();

        private final Deque<TimeToLiveStatus> statuses;
        int updates;

        FakeTableSetup(TimeToLiveStatus... statuses) {
            this.statuses = new ArrayDeque<>(List.of(statuses));
        }

        @Override
        public CreateTableResponse createTable(CreateTableRequest request) {
            throw ResourceInUseException.builder().message("Table already exists").build();
        }

        @Override
        public DescribeTableResponse describeTable(DescribeTableRequest request) {
            return DescribeTableResponse.builder().table(table -> table.tableStatus(TableStatus.ACTIVE)).build();
        }

        @Override
        public DescribeTimeToLiveResponse describeTimeToLive(DescribeTimeToLiveRequest request) {
            return DescribeTimeToLiveResponse.builder()
                    .timeToLiveDescription(description -> description.timeToLiveStatus(statuses.poll()))
                    .build();
        }

        @Override
        public UpdateTimeToLiveResponse updateTimeToLive(UpdateTimeToLiveRequest request) {
            updates++;
            throw REJECTED;
        }

        @Override
        public DynamoDbWaiter waiter() {
            return DynamoDbWaiter.builder().client(this).build();
        }

        @Override
        public String serviceName() {
            return SERVICE_NAME;
        }

        @Override
        public void close() {
            statuses.clear();
        }
    }
}
