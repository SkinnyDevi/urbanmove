package com.urbanmove.incidents.api;

import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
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
}
