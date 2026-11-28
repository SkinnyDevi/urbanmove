package com.urbanmove.acquisitions.contract;

import static com.urbanmove.acquisitions.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.acquisitions.contract.Contracts.assertResponseMatchesContract;

import com.urbanmove.acquisitions.integration.AcquisitionsTestSupport;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Respuestas REST y eventos de acquisitions contra acquisitions.yaml y los esquemas AsyncAPI. */
class AcquisitionsContractTest extends AcquisitionsTestSupport {
    private static final String ADMIN = token("admin");
    private static final String LIST = "/acquisitions";
    private static final String ONE = "/acquisitions/{acquisitionId}";

    @Test
    void healthMatchesTheContract() {
        assertResponseMatchesContract("GET", "/health", get("/health", null));
    }

    @Test
    void thePurchaseFlowMatchesTheRestAndEventContracts() {
        String key = UUID.randomUUID().toString();
        var created = request("POST", LIST, ADMIN, body(2, "las-canteras"), key);
        assertResponseMatchesContract("POST", LIST, created);
        assertResponseMatchesContract("POST", LIST, request("POST", LIST, ADMIN, body(2, "las-canteras"), key));
        String id = json(created).get("acquisitionId").asText();
        assertResponseMatchesContract("GET", ONE, get("/acquisitions/" + id, ADMIN));
        assertResponseMatchesContract("GET", LIST, get(LIST + "?limit=5", ADMIN));

        eventsFor(vehicleIds(json(created)), 2).forEach(Contracts::assertEventMatchesContract);
    }

    @Test
    void aPurchaseWithoutOptionalFieldsMatchesTheContract() {
        assertResponseMatchesContract("POST", LIST, post(LIST, ADMIN, Map.of("vehicleType", "BIKE",
                "model", "UrbanMove E-Bike City", "quantity", 1, "purchaseDate", "2026-11-01", "initialZoneId", "triana")));
    }

    @Test
    void errorsMatchTheContract() {
        String key = UUID.randomUUID().toString();
        request("POST", LIST, ADMIN, body(1, "tafira"), key);
        assertResponseMatchesContract("POST", LIST, request("POST", LIST, ADMIN, body(4, "tafira"), key));
        assertResponseMatchesContract("POST", LIST, post(LIST, ADMIN, body(1, "tafra")));
        assertResponseMatchesContract("POST", LIST, post(LIST, null, body(1, "tafira")));
        assertResponseMatchesContract("POST", LIST, post(LIST, token("user"), body(1, "tafira")));
        assertResponseMatchesContract("GET", ONE, get("/acquisitions/acq-missing", ADMIN));
        ZONES.down(true);
        try {
            assertResponseMatchesContract("POST", LIST, post(LIST, ADMIN, body(1, "tafira")));
        } finally {
            ZONES.down(false);
        }
    }
}
