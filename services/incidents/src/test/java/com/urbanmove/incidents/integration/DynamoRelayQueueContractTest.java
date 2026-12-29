package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.persistence.PersistencePorts;
import com.urbanmove.incidents.persistence.RelayQueueContract;
import java.time.Clock;

/** El contrato de cola de relés sobre DynamoDB. */
class DynamoRelayQueueContractTest extends RelayQueueContract {

    @Override
    protected PersistencePorts newPorts() {
        return TestTable.create().ports(Clock.systemUTC());
    }
}
