package com.urbanmove.incidents.infrastructure.health;

import static com.urbanmove.incidents.integration.LocalStack.DYNAMO;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Cada combinación de dependencias, con DynamoDB en LocalStack y los servicios por HTTP. */
class HealthTest extends HealthScenario {

    private static final String TABLE = "urbanmove-incidents-" + UUID.randomUUID();
    private static final String MISSING = "urbanmove-incidents-" + UUID.randomUUID();

    @AutoClose
    private final StubServer healthy = new StubServer(request -> StubReply.of(200, "{}"));

    @AutoClose
    private final StubServer failing = new StubServer(request -> StubReply.of(503, "private"));

    @BeforeAll
    static void createTable() {
        new IncidentsTable(DYNAMO, TABLE).createIfMissing();
    }

    @ParameterizedTest
    @CsvSource({
        "UP, UP, UP, 200", "UP, UP, DOWN, 200", "UP, DOWN, UP, 200", "UP, DOWN, DOWN, 200",
        "DOWN, UP, UP, 503", "DOWN, UP, DOWN, 503", "DOWN, DOWN, UP, 503", "DOWN, DOWN, DOWN, 503"
    })
    void onlyDynamoDbMakesTheServiceUnhealthy(String dynamodb, String availability, String maintenance, int status) {
        HttpResponse<String> response = healthWith(
                new TableCheck(DYNAMO, isUp(dynamodb) ? TABLE : MISSING),
                service("availability", (isUp(availability) ? healthy : failing).url()),
                service("maintenance", (isUp(maintenance) ? healthy : failing).url()));
        assertEquals(status, response.statusCode());
        JsonNode expected = json("""
                {"status": "%s", "service": "incidents-service",
                 "checks": {"dynamodb": "%s", "availability": "%s", "maintenance": "%s"}}
                """.formatted(status == 200 ? "UP" : "DOWN", dynamodb, availability, maintenance));
        assertEquals(expected, json(response.body()));
        long down = List.of(dynamodb, availability, maintenance).stream().filter(state -> !isUp(state)).count();
        assertEquals(down, logs.all().size());
    }

    @Test
    void theReasonIsLoggedWithTheCorrelationIdButNotReturned() throws Exception {
        HttpResponse<String> response =
                healthWith(new TableCheck(DYNAMO, MISSING), service("availability", failing.url()));
        String correlationId = response.headers().firstValue("X-Correlation-Id").orElseThrow();
        ILoggingEvent table = logs.next();
        ILoggingEvent service = logs.next();
        for (ILoggingEvent event : List.of(table, service)) {
            assertEquals(Level.WARN, event.getLevel());
            assertEquals(correlationId, event.getMDCPropertyMap().get("correlationId"));
        }
        assertTrue(reasonOf(table).startsWith("dynamodb: "), reasonOf(table));
        assertTrue(reasonOf(table).contains("ResourceNotFoundException"), reasonOf(table));
        assertEquals("availability: HTTP 503", reasonOf(service));
        assertEquals(
                "{\"status\":\"DOWN\",\"service\":\"incidents-service\","
                        + "\"checks\":{\"dynamodb\":\"DOWN\",\"availability\":\"DOWN\"}}",
                response.body());
    }

    @Test
    void theOtherServicesReceiveTheCorrelationIdOnTheirHealthPath() {
        HttpResponse<String> response = healthWith(service("maintenance", healthy.url()));
        assertEquals(1, healthy.requests().size());
        assertEquals("GET /health", healthy.requests().getFirst().method() + " "
                + healthy.requests().getFirst().uri());
        assertEquals(
                response.headers().allValues("X-Correlation-Id"),
                healthy.requests().getFirst().header("X-Correlation-Id"));
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 204, 302, 401, 404, 500})
    void anythingButA200IsDown(int status) {
        try (StubServer server = new StubServer(request -> StubReply.of(status, ""))) {
            JsonNode health = json(healthWith(service("maintenance", server.url())).body());
            assertEquals("DOWN", health.path("checks").path("maintenance").asText());
        }
    }

    private static boolean isUp(String state) {
        return state.equals("UP");
    }
}
