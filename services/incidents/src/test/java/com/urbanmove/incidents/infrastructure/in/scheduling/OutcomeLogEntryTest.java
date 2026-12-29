package com.urbanmove.incidents.infrastructure.in.scheduling;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.architecture.TransitionTable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.OrderObtained;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.PermanentFailure;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult.TransientFailure;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.MDC;

/** Nivel y campos del log de cada resultado del relé. */
class OutcomeLogEntryTest {

    private static final String ID = INCIDENT_ID.value();
    private static final String ORDER = ORDER_ID.value();

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(OutcomeLogEntry.class.getPackage());

    @ParameterizedTest
    @MethodSource("outcomes")
    void eachOutcomeIsLoggedOnce(RelayOutcome outcome, Level level, Map<String, Object> fields) {
        new OutcomeLogEntry(outcome).write();
        assertEquals(1, logs.all().size());
        ILoggingEvent event = logs.all().getFirst();
        assertEquals(level, event.getLevel());
        assertEquals(fields, CapturedLogs.fieldsOf(event));
        assertEquals(Map.of("correlationId", CORRELATION_ID.toString()), event.getMDCPropertyMap());
        assertNull(MDC.get("correlationId"));
    }

    @Test
    void everyOutcomeIsCovered() {
        assertEquals(
                TransitionTable.concreteTypes(RelayOutcome.class),
                outcomes().map(row -> row.get()[0].getClass().getSimpleName())
                        .collect(Collectors.toCollection(TreeSet::new)));
    }

    private static Stream<Arguments> outcomes() {
        return Stream.of(
                arguments(
                        new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, 2, ORDER_ID),
                        Level.INFO, Map.of("incidentId", ID, "attempts", 2, "maintenanceOrderId", ORDER)),
                arguments(
                        new RelayOutcome.WillRetry(INCIDENT_ID, CORRELATION_ID, 1, ERROR, T0),
                        Level.WARN, Map.of("incidentId", ID, "attempts", 1, "error", ERROR.text(), "retryAt", T0)),
                arguments(
                        new RelayOutcome.Failed(INCIDENT_ID, CORRELATION_ID, 5, ERROR),
                        Level.ERROR, Map.of("incidentId", ID, "attempts", 5, "error", ERROR.text())),
                arguments(
                        new RelayOutcome.Superseded(INCIDENT_ID, CORRELATION_ID, 1, new TransientFailure(ERROR)),
                        Level.WARN, Map.of("incidentId", ID, "attempts", 1, "error", ERROR.text())),
                arguments(
                        new RelayOutcome.NotRecorded(INCIDENT_ID, CORRELATION_ID, 3, new PermanentFailure(ERROR)),
                        Level.WARN, Map.of("incidentId", ID, "attempts", 3, "error", ERROR.text())),
                arguments(
                        new RelayOutcome.NotRecorded(INCIDENT_ID, CORRELATION_ID, 3, new OrderObtained(ORDER_ID)),
                        Level.WARN, Map.of("incidentId", ID, "attempts", 3, "maintenanceOrderId", ORDER)),
                arguments(
                        new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID),
                        Level.DEBUG, Map.of("incidentId", ID)));
    }
}
