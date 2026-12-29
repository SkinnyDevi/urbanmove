package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.CapturedLogs.fieldsOf;
import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.api.Operations;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/** Hechos de negocio que se registran, sin datos privados. */
class RequestLogsTest extends ApiScenario {

    private static final Incident INCIDENT = inProgress(new Queued(T0));

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(IncidentsApi.class.getPackage());

    @Test
    void aNewIncidentIsLoggedOnce() throws Exception {
        useCases.answerWith(new ReportIncident.Outcome.Reported(INCIDENT));
        sendIdentified(Operations.REPORT.as(USER_TOKEN));
        assertInfo("Incident reported", Map.of("incidentId", "inc-0089"));
        useCases.answerWith(new ReportIncident.Outcome.Replayed(INCIDENT));
        sendIdentified(Operations.REPORT.as(USER_TOKEN));
        assertEquals(1, logs.all().size());
    }

    @Test
    void eachAppliedActionIsLoggedWithItsName() throws Exception {
        useCases.answerWith(new PerformIncidentAction.Outcome.Applied(INCIDENT));
        List<Call> actions =
                List.of(Operations.START, Operations.RESOLVE, Operations.REJECT, Operations.RETRY_RELAY);
        for (Call action : actions) {
            sendIdentified(action.as(ADMIN_TOKEN));
        }
        for (ActionName name : ActionName.values()) {
            assertInfo("Incident action applied", Map.of("incidentId", "inc-0089", "action", name));
        }
        useCases.answerWith(new PerformIncidentAction.Outcome.Replayed(INCIDENT));
        sendIdentified(Operations.START.as(ADMIN_TOKEN));
        assertEquals(actions.size(), logs.all().size());
    }

    private void sendIdentified(Call call) {
        assertTrue(send(call.with("X-Correlation-Id", CORRELATION_ID.toString())).statusCode() < 300);
    }

    private void assertInfo(String message, Map<String, Object> fields) throws InterruptedException {
        ILoggingEvent event = logs.next();
        assertEquals(Level.INFO, event.getLevel());
        assertEquals(message, event.getFormattedMessage());
        assertEquals(fields, fieldsOf(event));
        assertEquals(CORRELATION_ID.toString(), event.getMDCPropertyMap().get("correlationId"));
    }
}
