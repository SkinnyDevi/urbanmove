package com.urbanmove.incidents.unit;

import com.urbanmove.incidents.persistence.IncidentListingContract;
import com.urbanmove.incidents.persistence.PersistencePorts;

/** El contrato de listado sobre el falso en memoria. */
class InMemoryIncidentListingContractTest extends IncidentListingContract {

    @Override
    protected PersistencePorts newPorts() {
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        return new PersistencePorts(store, store, store, store);
    }
}
