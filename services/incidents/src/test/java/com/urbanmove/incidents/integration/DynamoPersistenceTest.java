package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.integration.LocalStack.TestTable;
import com.urbanmove.incidents.unit.IncidentListingContract;
import com.urbanmove.incidents.unit.IncidentStoreContract;
import com.urbanmove.incidents.unit.PersistencePorts;
import com.urbanmove.incidents.unit.RelayQueueContract;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Los tres contratos de persistencia sobre DynamoDB. */
class DynamoPersistenceTest {

    private static PersistencePorts emptyPorts() {
        return TestTable.create().ports(Clock.systemUTC());
    }

    /** El contrato de listado sobre DynamoDB. */
    @Nested
    class Listing extends IncidentListingContract {

        private static final int MORE_THAN_ONE_BATCH = 120;

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }

        @Test
        void aPageIsFilledEvenIfTheFilterDiscardsWholeBatches() {
            Incident oldest = seed(ListedIncident.at("inc-first", T0).on("veh-2").open());
            for (int position = 1; position <= MORE_THAN_ONE_BATCH; position++) {
                seed(ListedIncident.at("inc-" + position, T0.plusMillis(position)).open());
            }
            Incident newest = seed(ListedIncident.at("inc-last", T0.plusSeconds(1)).on("veh-2").open());
            List<Incident> matching = List.of(newest, oldest);
            assertEquals(matching, allPages(Filters.vehicle("veh-2"), 2));
            assertEquals(matching, allPages(Filters.vehicle("veh-2"), 1));
            assertEquals(matching, allPages(Filters.vehicle("veh-2").reportedBy(USER.userId()), 1));
        }
    }

    /** El contrato de almacén de incidencias sobre DynamoDB. */
    @Nested
    class Store extends IncidentStoreContract {

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }
    }

    /** El contrato de cola de relés sobre DynamoDB. */
    @Nested
    class Queue extends RelayQueueContract {

        @Override
        protected PersistencePorts newPorts() {
            return emptyPorts();
        }
    }
}
