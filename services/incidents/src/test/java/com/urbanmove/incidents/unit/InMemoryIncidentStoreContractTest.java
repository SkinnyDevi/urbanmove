package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.persistence.IncidentStoreContract;
import com.urbanmove.incidents.persistence.PersistencePorts;

/** El contrato de almacén de incidencias sobre el falso en memoria. */
class InMemoryIncidentStoreContractTest extends IncidentStoreContract {

    @Override
    protected PersistencePorts newPorts() {
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        return new PersistencePorts(store, store, store, store);
    }
}
