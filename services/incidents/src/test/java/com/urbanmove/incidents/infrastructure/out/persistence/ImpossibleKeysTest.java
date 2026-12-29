package com.urbanmove.incidents.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.persistence.Filters;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Una clave de más de 2048 bytes no llega a DynamoDB, que rechazaría la petición; la de 2048 justos sí. */
class ImpossibleKeysTest {

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final DynamoIncidentReader reader = new DynamoIncidentReader(dynamo, "incidents");

    @ParameterizedTest
    @CsvSource({"2048, 1", "2049, 0"})
    void aLongIncidentKeyIsNotRead(int keyLength, int calls) {
        reader.findById(new IncidentId("inc-" + "a".repeat(keyLength - "INCIDENT#inc-".length())));
        assertEquals(calls, dynamo.reads.size());
    }

    @ParameterizedTest
    @CsvSource({"2048, 1", "2049, 0"})
    void aLongUserPartitionIsNotQueried(int keyLength, int calls) {
        UserId userId = new UserId("usr-" + "a".repeat(keyLength - "USER#usr-".length()));
        reader.list(Filters.NONE.reportedBy(userId), new PageRequest(new Limit(1), Optional.empty()));
        assertEquals(calls, dynamo.queries.size());
    }

    /** DynamoDB cuenta bytes: esta letra ocupa dos. */
    @ParameterizedTest
    @CsvSource({"PARTITION, 1024", "SORT, 512"})
    void theLimitsAreInBytes(KeyLimit limit, int longest) {
        assertTrue(limit.admits("\u00f1".repeat(longest)));
        assertFalse(limit.admits("\u00f1".repeat(longest) + "a"));
    }
}
