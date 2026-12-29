package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoRelayQueue;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** Relés cuya incidencia no se puede leer: se registran y no detienen a los demás. */
class UnreadableQueueTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(DynamoRelayQueue.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final TestTable table = TestTable.create();
    private final PersistencePorts ports = table.ports(Clock.systemUTC());

    @BeforeEach
    void captureLogs() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
    }

    @Test
    void theOldestUnreadableIncidentsDoNotBlockTheQueue() {
        seed("inc-1", 1);
        seed("inc-2", 2);
        seed("inc-3", 3);
        Incident readable = seed("inc-4", 4);
        table.overwrite("INCIDENT#inc-1", "status", "BROKEN");
        table.delete("INCIDENT#inc-2");
        table.overwrite("RELAY#inc-3", "incidentId", "broken");
        assertEquals(List.of(readable), ports.queue().findDue(T0.plusSeconds(60), 1));
        assertEquals(List.of("INCIDENT#inc-1", "INCIDENT#inc-2", "RELAY#inc-3"), loggedItems());
        assertEquals(List.of(Level.ERROR), logs.list.stream().map(ILoggingEvent::getLevel).distinct().toList());
    }

    private Incident seed(String incidentId, int dueInSeconds) {
        Incident incident = open(new IncidentId(incidentId), new Queued(T0.plusSeconds(dueInSeconds)));
        ports.seed(incident);
        return incident;
    }

    private List<Object> loggedItems() {
        return logs.list.stream().map(event -> event.getKeyValuePairs().getFirst().value).toList();
    }
}
