package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.ProductionLogs;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Operations;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/** Un fallo inesperado queda en los logs de producción y no se cuenta al cliente. */
class UnexpectedFailureTest extends ApiScenario {

    @AutoClose
    private final ProductionLogs logs = ProductionLogs.start();

    @Test
    void anExceptionIsLoggedAndRevealsNothing() {
        useCases.run(input -> {
            throw new IllegalStateException("private detail");
        });
        assertHiddenFromTheClient();
        assertLogged("java.lang.IllegalStateException: private detail");
    }

    /** De los `Error` se ocupa Javalin, que los escribe con su propio logger. */
    @Test
    void anErrorIsLoggedAndRevealsNothing() {
        useCases.run(input -> {
            throw new StackOverflowError("private detail");
        });
        assertHiddenFromTheClient();
        assertLogged("java.lang.StackOverflowError: private detail");
    }

    private void assertHiddenFromTheClient() {
        JsonNode problem = assertProblem(500, "/problems/internal", send(
                Operations.GET.as(USER_TOKEN).with("X-Correlation-Id", CORRELATION_ID.toString())));
        assertFalse(problem.toString().contains("private"), problem.toString());
        assertFalse(problem.toString().contains("java"), problem.toString());
        assertEquals("/incidents/inc-0089", problem.path("instance").asText());
    }

    private void assertLogged(String cause) {
        List<String> lines = logs.lines();
        assertEquals(1, lines.size(), lines::toString);
        JsonNode line = json(lines.getFirst());
        assertEquals("ERROR", line.path("level").asText());
        assertEquals(CORRELATION_ID.toString(), line.path("correlationId").asText());
        String exception = line.path("context").path("exception").asText();
        assertTrue(exception.startsWith(cause), exception);
    }
}
