package com.urbanmove.incidents.infrastructure.out.maintenance;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.contract.ServiceContract.MAINTENANCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.http.ReceivedRequest;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import com.urbanmove.incidents.unit.MutableClock;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Las peticiones enviadas cumplen `maintenance.yaml`. */
class MaintenanceRequestsTest {

    private final MutableClock clock = new MutableClock(Instant.now());

    @AutoClose
    private final StubServer server = new StubServer(request -> StubReply.of(500, ""));
    private final MaintenanceAdapter adapter =
            MaintenanceAdapter.callingTo(server.url(), TimedHttpClient.MAX_TIMEOUT, clock);

    @ParameterizedTest
    @CsvSource({"BREAKDOWN, BREAKDOWN", "LOCK_ISSUE, BREAKDOWN", "VANDALISM, VANDALISM"})
    void anOrderIsOpenedWithTheDataOfTheIncident(IncidentType.WithOrder type, String reason) throws Exception {
        MaintenanceOrderRequest request = MaintenanceAdapter.requestFor(type, "Freno \"roto\" \uD83D\uDEB2\n");
        adapter.orders().open(request, CORRELATION_ID);
        ReceivedRequest received = onlyRequest();
        MAINTENANCE.assertAccepts(received);
        assertEquals("POST /maintenance-orders", received.method() + " " + received.uri());
        assertEquals(List.of(request.idempotencyKey().toString()), received.header("Idempotency-Key"));
        JsonNode expected = new ObjectMapper().createObjectNode()
                .put("vehicleId", "veh-0042")
                .put("vehicleType", "SCOOTER")
                .put("reason", reason)
                .put("zoneId", "tafira")
                .put("notes", "inc-0089: Freno \"roto\" \uD83D\uDEB2\n");
        assertEquals(expected, new ObjectMapper().readTree(received.body()));
    }

    @Test
    void theLongestDescriptionStillFitsInTheContract() {
        adapter.orders().open(
                MaintenanceAdapter.requestFor(IncidentType.WithOrder.BREAKDOWN, "ñ".repeat(1_000)), CORRELATION_ID);
        MAINTENANCE.assertAccepts(onlyRequest());
    }

    @Test
    void theActiveOrderIsSearchedByVehicleInEveryActiveStatus() {
        adapter.findActive();
        ReceivedRequest received = onlyRequest();
        MAINTENANCE.assertAccepts(received);
        assertEquals(
                "GET /maintenance-orders?vehicleId=veh-0042"
                        + "&status=PENDING,WITHDRAWN,CHARGING,REPAIRING,READY_FOR_SERVICE",
                received.method() + " " + received.uri());
    }

    @Test
    void bothCallsCarryTheCorrelationIdAndAFreshServiceToken() throws Exception {
        adapter.open();
        clock.advance(Duration.ofSeconds(1));
        adapter.findActive();
        for (ReceivedRequest request : server.requests()) {
            assertEquals(List.of(CORRELATION_ID.toString()), request.header("X-Correlation-Id"));
            String token = request.header("Authorization").getFirst().substring("Bearer ".length());
            assertEquals("svc-incidents", SignedJWT.parse(token).getJWTClaimsSet().getSubject());
        }
        assertNotEquals(
                server.requests().getFirst().header("Authorization"),
                server.requests().getLast().header("Authorization"));
        assertTrue(server.requests().getLast().header("Idempotency-Key").isEmpty());
    }

    private ReceivedRequest onlyRequest() {
        assertEquals(1, server.requests().size());
        return server.requests().getFirst();
    }
}
