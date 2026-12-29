package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.persistence.IncidentStoreContract;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;

/** El contrato de almacén de incidencias sobre DynamoDB. */
class DynamoIncidentStoreContractTest extends IncidentStoreContract {

    @Override
    protected PersistencePorts newPorts() {
        return TestTable.create().ports(Clock.systemUTC());
    }
}
