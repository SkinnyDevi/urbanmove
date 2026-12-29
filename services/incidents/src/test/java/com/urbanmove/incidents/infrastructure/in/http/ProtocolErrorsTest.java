package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.api.ApiScenario;
import com.urbanmove.incidents.api.Call;
import com.urbanmove.incidents.infrastructure.http.RawHttp;
import io.javalin.http.HttpStatus;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Errores del protocolo HTTP, que no decide ninguna operación. */
class ProtocolErrorsTest extends ApiScenario {

    private static final String CLOSE = "Host: x\r\nConnection: close\r\n";

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(IncidentsApi.class.getPackage());

    @ParameterizedTest
    @ValueSource(strings = {"/", "/incident", "/incidents/inc-1/start/now", "/health/live"})
    void anUnknownPathIsNotFound(String path) {
        JsonNode problem = assertProblem(404, "/problems/not-found", send(Call.get(path)));
        assertEquals("Not found", problem.path("title").asText());
        assertEquals(path, problem.path("instance").asText());
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /incidents, 'GET, POST'",
        "DELETE, /incidents/inc-1, GET",
        "GET, /incidents/inc-1/start, POST",
        "POST, /health, GET",
        "OPTIONS, /incidents, 'GET, POST'"
    })
    void aKnownPathWithAnotherMethodIsNotAllowed(String method, String path, String allowed) {
        HttpResponse<String> response = send(new Call(method, path, Map.of(), ""));
        assertProblem(405, "/problems/method-not-allowed", response);
        assertEquals(List.of(allowed), response.headers().allValues("Allow"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health", "/incidents", "/incidents/inc-1"})
    void headIsNotAnsweredAsIfItHadWorked(String path) {
        HttpResponse<String> response = send(new Call("HEAD", path, Map.of(), ""));
        assertEquals(405, response.statusCode());
        assertEquals(List.of("GET"), response.headers().allValues("Allow"));
    }

    @Test
    void aBodyThatIsTooLargeIsRejectedWithoutReadingIt() {
        Call call = Call.post("/incidents", " ".repeat(1_000_001)).as(USER_TOKEN);
        assertProblem(413, "/problems/content-too-large", send(call));
    }

    @ParameterizedTest
    @CsvSource({
        "GET /incidents/%zz HTTP/1.1, 400, /problems/bad-request",
        "GET /incidents HTTP/9.9, 505, /problems/http-version-not-supported",
        "GARBAGE, 400, /problems/bad-request"
    })
    void aRequestThatDoesNotReachTheApiGetsAProblemToo(String line, int status, String type) throws Exception {
        RawHttp reply = RawHttp.exchange(server.port(), line + "\r\n" + CLOSE + "\r\n");
        JsonNode problem = json(reply.body());
        assertEquals(status + " " + type, reply.status() + " " + problem.path("type").asText());
        assertEquals("application/problem+json", reply.header("Content-Type").orElse(""));
        String correlationId = reply.header("X-Correlation-Id").orElseThrow();
        assertEquals(correlationId, UUID.fromString(correlationId).toString());
        assertEquals(correlationId, problem.path("correlationId").asText());
    }

    /** Si Jetty no llega a leer las cabeceras, como con `%zz`, no hay ninguno que devolver. */
    @ParameterizedTest
    @ValueSource(strings = {"GET /incidents/%C3 HTTP/1.1", "GET /incidents/{a} HTTP/1.1", "OPTIONS * HTTP/1.1"})
    void aRequestThatDoesNotReachTheApiKeepsItsCorrelationId(String line) throws Exception {
        RawHttp reply = RawHttp.exchange(
                server.port(), line + "\r\nX-Correlation-Id: " + CORRELATION_ID + "\r\n" + CLOSE + "\r\n");
        assertEquals(CORRELATION_ID.toString(), reply.header("X-Correlation-Id").orElseThrow());
        assertEquals(CORRELATION_ID.toString(), json(reply.body()).path("correlationId").asText());
    }

    @Test
    void anUnreadableBodyIsAnErrorOfTheClient() throws Exception {
        RawHttp reply = RawHttp.exchange(server.port(), "POST /incidents HTTP/1.1\r\n" + CLOSE
                + "Authorization: Bearer " + USER_TOKEN + "\r\nTransfer-Encoding: chunked\r\n\r\nZZ\r\nabc\r\n");
        assertEquals(400, reply.status());
        assertEquals("/problems/bad-request", json(reply.body()).path("type").asText());
        assertEquals(List.of(), logs.all());
    }

    @Test
    void aServerErrorAlwaysHasItsOwnType() {
        assertEquals(Problem.internal(), Problem.protocol(HttpStatus.INTERNAL_SERVER_ERROR));
    }
}
