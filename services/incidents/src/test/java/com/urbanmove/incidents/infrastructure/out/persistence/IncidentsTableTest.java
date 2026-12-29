package com.urbanmove.incidents.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveStatus;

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
}
