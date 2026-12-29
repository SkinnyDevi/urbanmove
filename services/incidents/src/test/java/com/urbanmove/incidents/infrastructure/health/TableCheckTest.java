package com.urbanmove.incidents.infrastructure.health;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

/** Una tabla que existe solo sirve si está activa. */
class TableCheckTest {

    @ParameterizedTest
    @EnumSource(names = "UNKNOWN_TO_SDK_VERSION", mode = EnumSource.Mode.EXCLUDE)
    void onlyAnActiveTableIsUp(TableStatus status) {
        ProbeResult expected = status == TableStatus.ACTIVE
                ? new ProbeResult.Up()
                : new ProbeResult.Down("table is " + status);
        assertEquals(expected, new TableCheck(new TableIn(status), "incidents").probe(UUID.randomUUID()));
    }

    /** DynamoDB con la tabla en un estado fijo. */
    private record TableIn(TableStatus status) implements DynamoDbClient {

        @Override
        public DescribeTableResponse describeTable(DescribeTableRequest request) {
            assertEquals("incidents", request.tableName());
            return DescribeTableResponse.builder().table(table -> table.tableStatus(status)).build();
        }

        @Override
        public String serviceName() {
            return SERVICE_NAME;
        }

        @Override
        public void close() {
            throw new UnsupportedOperationException("The check does not own the client");
        }
    }
}
