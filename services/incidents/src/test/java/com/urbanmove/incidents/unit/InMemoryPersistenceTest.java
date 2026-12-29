package com.urbanmove.incidents.unit;

import org.junit.jupiter.api.Nested;

/** Los tres contratos de persistencia sobre el falso en memoria. */
class InMemoryPersistenceTest {

    private static PersistencePorts emptyPorts() {
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        return new PersistencePorts(store, store, store, store);
    }

    /** El contrato de listado sobre el falso en memoria. */
    @Nested
    class Listing extends IncidentListingContract {

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }
    }

    /** El contrato de almacén de incidencias sobre el falso en memoria. */
    @Nested
    class Store extends IncidentStoreContract {

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }
    }

    /** El contrato de cola de relés sobre el falso en memoria. */
    @Nested
    class Queue extends RelayQueueContract {

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }
    }
}
