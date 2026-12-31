package com.urbanmove.incidents.infrastructure.out.maintenance;

import static com.urbanmove.incidents.contract.MaintenanceReplies.activeOrderExists;
import static com.urbanmove.incidents.contract.MaintenanceReplies.created;
import static com.urbanmove.incidents.contract.MaintenanceReplies.found;
import static com.urbanmove.incidents.contract.MaintenanceReplies.problem;
import static com.urbanmove.incidents.contract.MaintenanceReplies.replayed;
import static com.urbanmove.incidents.contract.MaintenanceReplies.unidentifiedActiveOrder;
import static com.urbanmove.incidents.contract.ServiceContract.MAINTENANCE;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.model.incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.infrastructure.http.BrokenServer;
import com.urbanmove.incidents.infrastructure.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import com.urbanmove.incidents.infrastructure.security.ServiceTokenIssuer;
import com.urbanmove.incidents.unit.IncidentSamples;
import com.urbanmove.incidents.unit.MutableClock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Significado de cada respuesta de `maintenance`, siempre con una sola llamada, y peticiones que se le envían. */
class HttpMaintenanceOrdersTest {

    private static final MaintenanceOrderId ORDER = new MaintenanceOrderId("mnt-7");
    private static final MaintenanceFailure UNREADABLE = new MaintenanceFailure.UnreadableReply();
    private static final OpenOrderReply UNIDENTIFIED = new OpenOrderReply.ActiveOrderUnidentified();
    private static final MaintenanceFailure UNREACHABLE = new MaintenanceFailure.Unreachable();
    private static final Duration SHORT = Duration.ofMillis(500);

    @ParameterizedTest
    @MethodSource({"openingReplies", "failures"})
    void openingAnOrder(StubReply reply, OpenOrderReply expected) {
        try (StubServer server = new StubServer(request -> reply)) {
            assertEquals(expected, MaintenanceAdapter.callingTo(server.url()).open());
            assertEquals(1, server.requests().size());
        }
    }

    @ParameterizedTest
    @MethodSource({"searchReplies", "failures"})
    void searchingTheActiveOrder(StubReply reply, ActiveOrderReply expected) {
        try (StubServer server = new StubServer(request -> reply)) {
            assertEquals(expected, MaintenanceAdapter.callingTo(server.url()).findActive());
            assertEquals(1, server.requests().size());
        }
    }

    /** Con `maintenance` mudo o cortado a medias, una sola llamada por operación y conexión cerrada. */
    @ParameterizedTest
    @EnumSource(Ending.class)
    @Timeout(20)
    void anIncompleteReplyIsNotRepeated(Ending ending) throws Exception {
        for (String partialReply : new String[] {"", "HTTP/1.1 201 Created\r\nContent-Length: 99\r\n\r\n{\"mai"}) {
            try (BrokenServer server = new BrokenServer(partialReply, ending)) {
                MaintenanceAdapter adapter =
                        MaintenanceAdapter.callingTo(server.url(), SHORT, Clock.systemUTC());
                assertEquals(UNREACHABLE, adapter.open());
                assertEquals(1, server.requests());
                assertEquals(UNREACHABLE, adapter.findActive());
                assertEquals(2, server.requests());
                assertTrue(ending == Ending.CUT || server.clientClosed(2));
            }
        }
    }

    @Test
    @Timeout(20)
    void aRefusedConnectionIsUnreachable() throws Exception {
        BrokenServer server = new BrokenServer("", Ending.CUT);
        server.close();
        MaintenanceAdapter adapter = MaintenanceAdapter.callingTo(server.url());
        assertEquals(UNREACHABLE, adapter.open());
        assertEquals(UNREACHABLE, adapter.findActive());
    }

    private static Stream<Arguments> openingReplies() {
        String otherOrder = "{\"type\": \"/problems/active-order-exists\", \"existingOrderId\": %s}";
        return Stream.of(
                arguments(created("mnt-7"), new OpenOrderReply.OrderOpened(ORDER)),
                arguments(replayed("mnt-7"), new OpenOrderReply.OrderOpened(ORDER)),
                arguments(StubReply.of(201, "{\"maintenanceOrderId\": \"NOT VALID\"}"), UNREADABLE),
                arguments(StubReply.of(200, "{}"), UNREADABLE),
                arguments(StubReply.of(202, created("mnt-7").body()), UNREADABLE),
                arguments(activeOrderExists("mnt-7"), new OpenOrderReply.ActiveOrder(ORDER)),
                arguments(unidentifiedActiveOrder(), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("null")), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("7")), UNIDENTIFIED),
                arguments(StubReply.of(409, otherOrder.formatted("\"NOT VALID\"")), UNIDENTIFIED),
                arguments(
                        StubReply.of(400, activeOrderExists("mnt-7").body()),
                        new MaintenanceFailure.Refused("HTTP 400 /problems/active-order-exists")));
    }

    private static Stream<Arguments> searchReplies() {
        return Stream.of(
                arguments(found("mnt-7"), new ActiveOrderReply.OrderFound(ORDER)),
                arguments(found("mnt-7", "mnt-8"), new ActiveOrderReply.OrderFound(ORDER)),
                arguments(found(), new ActiveOrderReply.NoActiveOrder()),
                arguments(StubReply.of(200, "{\"items\": [{\"maintenanceOrderId\": \"NOT VALID\"}]}"), UNREADABLE),
                arguments(StubReply.of(200, "{\"items\": null}"), UNREADABLE),
                arguments(StubReply.of(201, found("mnt-7").body()), UNREADABLE));
    }

    /** Fallos que significan lo mismo en las dos llamadas. */
    private static Stream<Arguments> failures() {
        return Stream.of(
                arguments(StubReply.of(200, ""), UNREADABLE),
                arguments(StubReply.of(200, "<html></html>"), UNREADABLE),
                arguments(StubReply.of(204, ""), UNREADABLE),
                arguments(StubReply.of(302, ""), UNREADABLE),
                arguments(StubReply.of(399, ""), UNREADABLE),
                arguments(problem(400, "/problems/validation"), refused("HTTP 400 /problems/validation")),
                arguments(problem(401, "/problems/unauthorized"), refused("HTTP 401 /problems/unauthorized")),
                arguments(problem(403, "/problems/forbidden"), refused("HTTP 403 /problems/forbidden")),
                arguments(StubReply.of(404, "Private body"), refused("HTTP 404")),
                arguments(StubReply.of(422, "{\"type\": \"private words\"}"), refused("HTTP 422")),
                arguments(StubReply.of(408, ""), new MaintenanceFailure.Unreachable()),
                arguments(
                        problem(409, "/problems/idempotency-key-reused"),
                        refused("HTTP 409 /problems/idempotency-key-reused")),
                arguments(StubReply.of(409, "Private body"), UNREADABLE),
                arguments(StubReply.of(409, "{\"type\": \"\"}"), UNREADABLE),
                arguments(StubReply.of(409, "{\"existingOrderId\": \"mnt-7\"}"), UNREADABLE),
                arguments(StubReply.of(429, ""), new MaintenanceFailure.Overloaded()),
                arguments(StubReply.of(499, ""), refused("HTTP 499")),
                arguments(StubReply.of(500, ""), new MaintenanceFailure.ServerFailure()),
                arguments(StubReply.of(503, ""), new MaintenanceFailure.ServerFailure()));
    }

    private static MaintenanceFailure refused(String detail) {
        return new MaintenanceFailure.Refused(detail);
    }

    /** Las peticiones enviadas cumplen `maintenance.yaml`. */
    @Nested
    class Requests {

        private final MutableClock clock = new MutableClock(Instant.now());

        @AutoClose
        private final StubServer server = new StubServer(request -> StubReply.of(500, ""));
        private final MaintenanceAdapter adapter =
                MaintenanceAdapter.callingTo(server.url(), TimedHttpClient.MAX_TIMEOUT, clock);

        @ParameterizedTest
        @CsvSource({"BREAKDOWN, BREAKDOWN", "LOCK_ISSUE, BREAKDOWN", "VANDALISM, VANDALISM"})
        void anOrderIsOpenedWithTheDataOfTheIncident(WithOrder type, String reason) throws Exception {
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
                    MaintenanceAdapter.requestFor(WithOrder.BREAKDOWN, "ñ".repeat(1_000)), CORRELATION_ID);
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

    /** Llamadas del adaptador real a un `maintenance` de prueba. */
    record MaintenanceAdapter(HttpMaintenanceOrders orders) {

        static MaintenanceAdapter callingTo(ServiceUrl url) {
            return callingTo(url, TimedHttpClient.MAX_TIMEOUT, Clock.systemUTC());
        }

        static MaintenanceAdapter callingTo(ServiceUrl url, Duration timeout, Clock clock) {
            JwtSecret secret = new JwtSecret("test-only-secret-of-32-characters");
            return new MaintenanceAdapter(new HttpMaintenanceOrders(
                    new TimedHttpClient(timeout), url, new ServiceTokenIssuer(secret, clock)));
        }

        OpenOrderReply open() {
            return orders.open(requestFor(WithOrder.BREAKDOWN, "Broken."), CORRELATION_ID);
        }

        ActiveOrderReply findActive() {
            return orders.findActive(VEHICLE.vehicleId(), CORRELATION_ID);
        }

        /** La misma petición que forma el dominio al reclamar el relé. */
        static MaintenanceOrderRequest requestFor(IncidentType type, String description) {
            Open incident = Open.from(IncidentSamples.report(INCIDENT_ID, type, description));
            if (incident.claimRelay(T0, POLICY) instanceof RelayClaim.Claimed claimed) {
                return claimed.request();
            }
            throw new AssertionError("The relay is not claimable");
        }
    }
}
