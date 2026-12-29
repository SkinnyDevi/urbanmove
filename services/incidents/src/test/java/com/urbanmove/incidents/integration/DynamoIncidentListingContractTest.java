package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.persistence.Filters;
import com.urbanmove.incidents.persistence.IncidentListingContract;
import com.urbanmove.incidents.persistence.ListedIncident;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El contrato de listado sobre DynamoDB. */
class DynamoIncidentListingContractTest extends IncidentListingContract {

    private static final int MORE_THAN_ONE_BATCH = 120;

    @Override
    protected PersistencePorts newPorts() {
        return TestTable.create().ports(Clock.systemUTC());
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
