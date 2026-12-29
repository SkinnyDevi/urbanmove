package com.urbanmove.incidents.infrastructure.out.availability;

import static com.urbanmove.incidents.contract.AvailabilityReplies.vehicle;
import static com.urbanmove.incidents.contract.ServiceContract.AVAILABILITY;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.contract.AvailabilityReplies;
import com.urbanmove.incidents.infrastructure.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.BrokenServer;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest.RequestContext;
import com.urbanmove.incidents.infrastructure.http.StubServer.ReceivedRequest;
import com.urbanmove.incidents.infrastructure.http.StubServer.StubReply;
import com.urbanmove.incidents.infrastructure.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.LongUnaryOperator;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Significado de cada respuesta de `availability` y llamadas que provoca. */
class HttpVehicleCatalogTest {

    private static final VehicleLookup FOUND = new VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());
    private static final VehicleLookup UNAVAILABLE = new VehicleLookup.Unavailable();
    private static final StubReply OVERLOADED = StubReply.of(429, "");

    private final Queue<StubReply> replies = new ConcurrentLinkedQueue<>();
    private final List<Long> longestPauses = new ArrayList<>();

    @AutoClose
    private final StubServer server = new StubServer(request -> replies.remove());

    @ParameterizedTest
    @ValueSource(strings = {"AVAILABLE", "RESERVED", "IN_USE", "LOW_BATTERY", "WITHDRAWN", "RETIRED"})
    void aVehicleIsFoundInAnyStatus(String status) {
        assertEquals(FOUND, find(vehicle(status)));
        assertEquals(1, server.requests().size());
    }

    @Test
    void theRequestFollowsTheContractWithTheIdentityOfTheUser() {
        find(vehicle("AVAILABLE"));
        ReceivedRequest request = server.requests().getFirst();
        AVAILABILITY.assertAccepts(request);
        assertEquals("GET /availability/vehicles/veh-0042", request.method() + " " + request.uri());
        assertEquals(List.of("Bearer user-token"), request.header("Authorization"));
        assertEquals(List.of(CORRELATION_ID.toString()), request.header("X-Correlation-Id"));
    }

    @Test
    void anUnknownVehicleIsNotFoundAtOnce() {
        StubReply unknown = AVAILABILITY.reply("GET", AvailabilityReplies.VEHICLE, 404, """
                {"type": "/problems/not-found", "title": "Not found", "status": 404,
                 "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01"}
                """);
        assertEquals(new VehicleLookup.NotFound(), find(unknown));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "<html></html>", "[]", "{}",
        "{\"vehicleType\": \"SCOOTER\"}",
        "{\"zoneId\": \"tafira\"}",
        "{\"vehicleType\": \"scooter\", \"zoneId\": \"tafira\"}",
        "{\"vehicleType\": \"SCOOTER\", \"zoneId\": \"NOT VALID\"}"
    })
    void anUnreadableVehicleIsUnavailableAtOnce(String body) {
        assertEquals(UNAVAILABLE, find(StubReply.of(200, body)));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 204, 302, 400, 401, 403, 407, 409, 410, 428, 430, 499})
    void anyOtherReplyIsUnavailableAtOnce(int status) {
        assertEquals(UNAVAILABLE, find(StubReply.of(status, "")));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503, 504, 599})
    void aTransientFailureIsUnavailableAfterThreeCalls(int status) {
        StubReply failure = StubReply.of(status, "");
        assertEquals(UNAVAILABLE, find(failure, failure, failure, vehicle("AVAILABLE")));
        assertEquals(3, server.requests().size());
        assertEquals(List.of(100L, 200L), longestPauses);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void theVehicleIsFoundIfAFailureClears(int failures) {
        for (int failure = 1; failure <= failures; failure++) {
            replies.add(OVERLOADED);
        }
        assertEquals(FOUND, find(vehicle("IN_USE")));
        assertEquals(failures + 1, server.requests().size());
        assertEquals(1, server.requests().stream().map(ReceivedRequest::headers).distinct().count());
    }

    private VehicleLookup find(StubReply... prepared) {
        replies.addAll(List.of(prepared));
        LookupRetries retries = new LookupRetries(3, Duration.ofMillis(100), Duration.ofSeconds(5), longest -> {
            longestPauses.add(longest);
            return 0;
        });
        Supplier<RequestContext> user = () -> new RequestContext("Bearer user-token", CORRELATION_ID);
        return new HttpVehicleCatalog(new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT), server.url(), retries, user)
                .find(VEHICLE.vehicleId());
    }

    /** Reintentos ante un `availability` que no responde, dentro del plazo total de la consulta. */
    @Nested
    @Timeout(20)
    class Deadline {

        private static final LongUnaryOperator NO_PAUSE = longest -> 0;
        private static final LongUnaryOperator LONGEST = longest -> longest;

        @AutoClose
        private final CapturedLogs logs = CapturedLogs.of(HttpVehicleCatalog.class.getPackage());

        @Test
        void aSilentServerIsCalledThreeTimesClosingEachConnection() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofMillis(1), Duration.ofSeconds(5), NO_PAUSE);
            try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
                assertEquals(UNAVAILABLE, find(server, Duration.ofMillis(500), retries));
                assertEquals(3, server.requests());
                assertTrue(server.clientClosed(3));
            }
            assertEquals(List.of(1, 2, 3), logs.all().stream().map(Deadline::callOf).toList());
            assertEquals(Level.WARN, logs.all().getFirst().getLevel());
            assertEquals(
                    Map.of("call", 1, "maxCalls", 3, "reply", "no complete reply in 500 ms"),
                    CapturedLogs.fieldsOf(logs.all().getFirst()));
        }

        @Test
        void aConnectionCutIsRepeatedExactlyTwice() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofMillis(1), Duration.ofSeconds(5), NO_PAUSE);
            try (BrokenServer server = new BrokenServer("", Ending.CUT)) {
                assertEquals(UNAVAILABLE, find(server, TimedHttpClient.MAX_TIMEOUT, retries));
                assertEquals(3, server.requests());
            }
        }

        @Test
        void eachPauseIsWaitedBeforeTheNextCall() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofMillis(100), Duration.ofSeconds(5), LONGEST);
            try (BrokenServer server = new BrokenServer("", Ending.CUT)) {
                long start = System.nanoTime();
                assertEquals(UNAVAILABLE, find(server, TimedHttpClient.MAX_TIMEOUT, retries));
                assertTrue(System.nanoTime() - start >= Duration.ofMillis(300).toNanos());
                assertEquals(3, server.requests());
            }
        }

        @Test
        void theLastCallIsShortenedToTheTotalTime() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofMillis(1), Duration.ofMillis(1_200), NO_PAUSE);
            try (BrokenServer server = new BrokenServer("", Ending.SILENCE)) {
                long start = System.nanoTime();
                assertEquals(UNAVAILABLE, find(server, Duration.ofSeconds(1), retries));
                long elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
                assertTrue(elapsedMillis >= 1_190 && elapsedMillis < 1_800, () -> elapsedMillis + " ms");
                assertEquals(2, server.requests());
            }
        }

        @Test
        void aPauseThatDoesNotFitEndsTheLookupAtOnce() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofSeconds(5), Duration.ofSeconds(5), LONGEST);
            try (BrokenServer server = new BrokenServer("", Ending.CUT)) {
                long start = System.nanoTime();
                assertEquals(UNAVAILABLE, find(server, TimedHttpClient.MAX_TIMEOUT, retries));
                assertTrue(System.nanoTime() - start < Duration.ofSeconds(3).toNanos());
                assertEquals(1, server.requests());
            }
        }

        @Test
        void anInterruptionDuringThePauseEndsTheLookupAndKeepsTheFlag() throws Exception {
            LookupRetries retries = new LookupRetries(3, Duration.ofMillis(1), Duration.ofSeconds(5), longest -> {
                Thread.currentThread().interrupt();
                return longest;
            });
            try (BrokenServer server = new BrokenServer("", Ending.CUT)) {
                VehicleLookup lookup = find(server, TimedHttpClient.MAX_TIMEOUT, retries);
                assertTrue(Thread.interrupted());
                assertEquals(UNAVAILABLE, lookup);
                assertEquals(1, server.requests());
            }
        }

        @Test
        void impossibleRetriesAreRejected() {
            Duration second = Duration.ofSeconds(1);
            assertThrows(IllegalArgumentException.class, () -> new LookupRetries(0, second, second, LONGEST));
            assertThrows(IllegalArgumentException.class, () -> new LookupRetries(1, Duration.ZERO, second, LONGEST));
            assertThrows(IllegalArgumentException.class, () -> new LookupRetries(1, second, Duration.ZERO, LONGEST));
        }

        @Test
        void theStandardRetriesPauseAnyTimeUpToTheExponentialLimit() {
            LookupRetries standard = LookupRetries.standard();
            assertEquals(3, standard.maxCalls());
            assertEquals(Duration.ofSeconds(5), standard.totalTime());
            for (int failedCall = 1; failedCall <= 2; failedCall++) {
                int call = failedCall;
                LongSummaryStatistics pauses = LongStream.range(0, 5_000)
                        .map(ignored -> standard.pauseAfter(call).toMillis())
                        .summaryStatistics();
                assertEquals(0, pauses.getMin());
                assertEquals(100L * failedCall, pauses.getMax());
            }
        }

        private static Object callOf(ILoggingEvent event) {
            return CapturedLogs.fieldsOf(event).get("call");
        }

        private static VehicleLookup find(BrokenServer server, Duration timeout, LookupRetries retries) {
            RequestContext user = new RequestContext("Bearer user-token", CORRELATION_ID);
            return new HttpVehicleCatalog(new TimedHttpClient(timeout), server.url(), retries, () -> user)
                    .find(VEHICLE.vehicleId());
        }
    }
}
