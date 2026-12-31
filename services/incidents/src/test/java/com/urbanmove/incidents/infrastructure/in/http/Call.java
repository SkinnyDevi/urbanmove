package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.VALID_REPORT;

import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Petición HTTP real a la API. */
public record Call(String method, String path, Map<String, String> headers, String body) {

    private static final Duration LIMIT = Duration.ofSeconds(30);

    public static Call get(String path) {
        return new Call("GET", path, Map.of(), "");
    }

    /** Lleva una clave de idempotencia nueva. */
    public static Call post(String path, String body) {
        return new Call("POST", path, Map.of("Idempotency-Key", UUID.randomUUID().toString()), body);
    }

    public Call as(String token) {
        return with("Authorization", "Bearer " + token);
    }

    public Call with(String header, String value) {
        Map<String, String> changed = new HashMap<>(headers);
        changed.put(header, value);
        return new Call(method, path, changed, body);
    }

    public Call without(String header) {
        Map<String, String> changed = new HashMap<>(headers);
        changed.remove(header);
        return new Call(method, path, changed, body);
    }

    /** Cierra su conexión al terminar, para que el servidor no la espere al cerrarse. */
    public HttpResponse<String> sendTo(int port) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(LIMIT)
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        try (HttpClient http = newClient()) {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException failure) {
            throw new IllegalStateException(method + " " + path + " got no response", failure);
        }
    }

    /** Usar antes `TimedHttpClient` fija la propiedad de la JVM que limita los reintentos del JDK. */
    private static HttpClient newClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(TimedHttpClient.MAX_TIMEOUT)
                .build();
    }

    /** Una petición válida, sin token, por cada operación de `/incidents`. */
    public interface Operations {

        Call REPORT = Call.post("/incidents", VALID_REPORT);
        Call LIST = Call.get("/incidents");
        Call GET = Call.get("/incidents/inc-0089");
        Call START = Call.post("/incidents/inc-0089/start", "");
        Call RESOLVE = Call.post("/incidents/inc-0089/resolve", "{\"resolution\": \"Fixed.\"}");
        Call REJECT = Call.post("/incidents/inc-0089/reject", "{\"reason\": \"Duplicate.\"}");
        Call RETRY_RELAY = Call.post("/incidents/inc-0089/retry-relay", "");

        List<Call> ALL = List.of(REPORT, LIST, GET, START, RESOLVE, REJECT, RETRY_RELAY);

        /** Las mismas operaciones con todos sus datos mal. */
        List<Call> INVALID = List.of(
                broken(Call.post("/incidents", "not json")),
                Call.get("/incidents?limit=0&status=UNKNOWN"),
                Call.get("/incidents/NOT-AN-ID"),
                broken(Call.post("/incidents/NOT-AN-ID/start", "")),
                broken(Call.post("/incidents/NOT-AN-ID/resolve", "not json")),
                broken(Call.post("/incidents/NOT-AN-ID/reject", "not json")),
                broken(Call.post("/incidents/NOT-AN-ID/retry-relay", "")));

        private static Call broken(Call call) {
            return call.without("Idempotency-Key");
        }
    }
}
