package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.persistence.RelayQueueContract;
import com.urbanmove.incidents.persistence.PersistencePorts;

/** El contrato de cola de relés sobre el falso en memoria. */
class InMemoryRelayQueueContractTest extends RelayQueueContract {

    @Override
    protected PersistencePorts newPorts() {
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        return new PersistencePorts(store, store, store, store);
    }
}
