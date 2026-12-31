package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import com.urbanmove.incidents.infrastructure.out.maintenance.HttpMaintenanceOrders;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import com.urbanmove.incidents.infrastructure.security.ServiceTokenIssuer;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AutoClose;

/** El relé completo: casos de uso y adaptadores reales, DynamoDB en LocalStack y `maintenance` por HTTP. */
abstract class HttpRelayScenario extends DynamoScenario {

    private static final JwtSecret SECRET = new JwtSecret("test-only-secret-of-32-characters");

    @AutoClose
    final StubMaintenance http = new StubMaintenance();

    @AutoClose
    final CapturedLogs logs = CapturedLogs.of(RelayScheduler.class.getPackage());

    /** Plazo de cada llamada a `maintenance`; un test puede acortarlo. */
    Duration timeout = TimedHttpClient.MAX_TIMEOUT;

    @Override
    MaintenanceOrders orders() {
        return new HttpMaintenanceOrders(
                new TimedHttpClient(timeout), http.url(), new ServiceTokenIssuer(SECRET, clock));
    }

    /** Planificador que hace un solo barrido durante el test. */
    RelayScheduler startScheduler(Duration closingWait) {
        return RelayScheduler.start(relayingFrom(ports.queue()), new SweepTiming(Duration.ofHours(1), closingWait));
    }

    static void awaitOpen(CountDownLatch latch) {
        try {
            assertTrue(latch.await(20, TimeUnit.SECONDS));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** Guarda una incidencia con su relé vencido; las de número menor se envían antes. */
    IncidentId queue(int number) {
        IncidentId incidentId = new IncidentId("inc-" + number);
        ports.seed(open(incidentId, new Queued(clock.instant().minusSeconds(1_000 - number))));
        return incidentId;
    }
}
