package com.urbanmove.telemetry.contract;

import static com.urbanmove.telemetry.contract.Contracts.assertEventMatchesContract;
import static com.urbanmove.telemetry.contract.Contracts.assertResponseMatchesContract;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetry.infrastructure.events.EventTranslator;
import com.urbanmove.telemetry.integration.TelemetryTestSupport;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Respuestas REST y eventos de telemetry contra telemetry.yaml y los esquemas AsyncAPI. */
class TelemetryContractTest extends TelemetryTestSupport {
    private static final String ADMIN = token("admin");
    private static final String READINGS = "/telemetry/readings";
    private static final String VEHICLES = "/telemetry/vehicles";
    private static final String VEHICLE = "/telemetry/vehicles/{vehicleId}";

    @Test
    void healthMatchesTheContract() {
        assertResponseMatchesContract("GET", "/health", get("/health", null));
    }

    @Test
    void readingsAndQueriesMatchTheRestAndEventContracts() {
        String id = registeredVehicle("tafira");
        Instant t = Instant.parse("2026-11-20T10:00:00Z");

        assertResponseMatchesContract("POST", READINGS, readings(reading(id, t, 40, 3.5), reading(id, t.plusSeconds(30), 8, 3.7),
                reading("veh-unknown", t, 50, 1.0)));
        assertResponseMatchesContract("GET", VEHICLE, get("/telemetry/vehicles/" + id, ADMIN));
        assertResponseMatchesContract("GET", VEHICLE, get("/telemetry/vehicles/veh-0004", ADMIN));
        assertResponseMatchesContract("GET", VEHICLES, get(VEHICLES + "?zoneId=tafira&batteryBelow=50&limit=5", ADMIN));

        assertEventMatchesContract(awaitEvents(id, 1).get(0));
    }

    @Test
    void errorsMatchTheContract() {
        assertResponseMatchesContract("POST", READINGS, post(READINGS, null, Map.of()));
        assertResponseMatchesContract("POST", READINGS, post(READINGS, token("maintenance"), Map.of()));
        assertResponseMatchesContract("POST", READINGS, post(READINGS, ADMIN, Map.of("readings", List.of())));
        assertResponseMatchesContract("GET", VEHICLES, get(VEHICLES, ADMIN));
        assertResponseMatchesContract("GET", VEHICLE, get("/telemetry/vehicles/veh-missing", ADMIN));
    }

    @Test
    void theContractExamplesOfConsumedEventsAreUnderstood() throws Exception {
        EventTranslator translator = new EventTranslator(new ObjectMapper());
        for (String type : new String[] {"VehiclePurchased", "RideFinished", "RelocationOrderCompleted",
                "VehicleReturnedToService"}) {
            String body = Files.readString(Contracts.CONTRACTS.resolve("asyncapi/examples/" + type + ".json"));
            assertTrue(translator.translate(body).isPresent(), type);
        }
        assertTrue(translator.translate(Files.readString(
                Contracts.CONTRACTS.resolve("asyncapi/examples/RideStarted.json"))).isEmpty());
    }
}
