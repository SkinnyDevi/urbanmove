package com.urbanmove.incidents.infrastructure.out.availability;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.VEHICLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.http.BrokenServer;
import com.urbanmove.incidents.http.BrokenServer.Ending;
import com.urbanmove.incidents.infrastructure.http.RequestContext;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.time.Duration;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.function.LongUnaryOperator;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Reintentos ante un `availability` que no responde, dentro del plazo total de la consulta. */
@Timeout(20)
class LookupDeadlineTest {

    private static final VehicleLookup UNAVAILABLE = new VehicleLookup.Unavailable();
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
        assertEquals(List.of(1, 2, 3), logs.all().stream().map(LookupDeadlineTest::callOf).toList());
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
