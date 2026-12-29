package com.urbanmove.incidents.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.in.http.IncidentsApi;
import com.urbanmove.incidents.infrastructure.in.http.IncidentsHttpServer;
import com.urbanmove.incidents.infrastructure.security.TokenVerifier;
import io.javalin.http.Context;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.AutoClose;

/** La API completa por HTTP, con casos de uso preparados por cada test. */
public abstract class ApiScenario {

    public static final String USER_TOKEN = Tokens.of("usr-0007", "user");
    public static final String TECHNICIAN_TOKEN = Tokens.of("usr-0102", "maintenance");
    public static final String ADMIN_TOKEN = Tokens.of("usr-0001", "admin");
    public static final String VALID_REPORT = """
            {"vehicleId": "veh-0042", "type": "BREAKDOWN", "description": "Broken brake."}""";

    private static final JsonMapper JSON = new JsonMapper();

    protected final ScriptedUseCases useCases = new ScriptedUseCases();
    protected final CurrentRequest currentRequest = new CurrentRequest();

    @AutoClose
    protected final IncidentsHttpServer server = IncidentsHttpServer.start(0, api(), currentRequest, closingWait());

    protected Duration closingWait() {
        return Duration.ofSeconds(5);
    }

    private IncidentsApi api() {
        return new IncidentsApi(
                useCases.asUseCases(),
                new TokenVerifier(Tokens.SECRET, Clock.systemUTC()),
                currentRequest,
                this::checkHealth);
    }

    /** Sustituye a `/health`, la única ruta sin usuario. */
    protected void checkHealth(Context ctx) {
        ctx.result("healthy");
    }

    protected HttpResponse<String> send(Call call) {
        return call.sendTo(server.port());
    }

    /** Comprueba el estado y el tipo de un error y devuelve su cuerpo. */
    protected static JsonNode assertProblem(int status, String type, HttpResponse<String> response) {
        JsonNode problem = json(response.body());
        assertEquals(status + " " + type, response.statusCode() + " " + problem.path("type").asText());
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(""));
        assertEquals(status, problem.path("status").asInt());
        assertEquals(
                response.headers().firstValue("X-Correlation-Id").orElse("missing"),
                problem.path("correlationId").asText());
        return problem;
    }

    public static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (JsonProcessingException malformed) {
            throw new AssertionError("Not a JSON document: " + text, malformed);
        }
    }
}
