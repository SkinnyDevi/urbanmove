package com.urbanmove.incidents.http;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Petición tal como llegó a un servidor de prueba. */
public record ReceivedRequest(String method, URI uri, Map<String, List<String>> headers, String body) {

    static ReceivedRequest from(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return new ReceivedRequest(
                exchange.getRequestMethod(), exchange.getRequestURI(), exchange.getRequestHeaders(), body);
    }

    public List<String> header(String name) {
        return headers.getOrDefault(name, List.of());
    }
}
