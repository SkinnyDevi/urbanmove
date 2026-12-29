package com.urbanmove.incidents.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.api.Tokens;
import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.in.scheduling.SweepTiming;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Docker mata el proceso a los 10 segundos, así que el cierre termina antes aunque nada responda. */
class StuckShutdownTest {

    private static final Duration DOCKER_LIMIT = Duration.ofSeconds(10);
    private static final ServiceConfig CONFIG = ServiceConfig.fromEnvironment(Map.of(
            "PORT", "0",
            "AVAILABILITY_URL", "http://127.0.0.1:1",
            "MAINTENANCE_URL", "http://127.0.0.1:1",
            "JWT_SECRET", Tokens.SECRET.value()));

    private final StuckDynamoDb dynamo = new StuckDynamoDb();

    @AfterEach
    void release() {
        dynamo.releaseRequest();
        dynamo.releaseRelay();
    }

    @Test
    void aStuckRequestAndAStuckRelayShareTheSameEightSeconds() throws Exception {
        IncidentsApplication application = startWithStuckRequest(ServiceTiming.standard());
        assertTrue(dynamo.relayStuck.await(10, TimeUnit.SECONDS));
        assertClosesWithin(Duration.ofSeconds(8), DOCKER_LIMIT, application);
    }

    @Test
    void aStuckRequestAloneIsGivenTheWholeClosingWait() throws Exception {
        dynamo.releaseRelay();
        SweepTiming sweeps = new SweepTiming(Duration.ofHours(1), Duration.ofSeconds(3));
        IncidentsApplication application =
                startWithStuckRequest(new ServiceTiming(StartupWait.standard(), sweeps));
        assertClosesWithin(sweeps.closingWait(), Duration.ofSeconds(5), application);
    }

    private IncidentsApplication startWithStuckRequest(ServiceTiming timing) throws InterruptedException {
        Connections connections = new Connections(new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT), dynamo);
        IncidentsApplication application = IncidentsApplication.start(CONFIG, connections, timing);
        int port = application.port();
        Thread.ofVirtual().start(() -> Operations.GET.as(ApiScenario.USER_TOKEN).sendTo(port));
        assertTrue(dynamo.requestStuck.await(10, TimeUnit.SECONDS));
        return application;
    }

    private void assertClosesWithin(Duration shortest, Duration longest, IncidentsApplication application) {
        long start = System.nanoTime();
        application.close();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(elapsed.compareTo(shortest) >= 0, elapsed::toString);
        assertTrue(elapsed.compareTo(longest) < 0, elapsed::toString);
        assertEquals(0, dynamo.closed.getCount());
    }
}
