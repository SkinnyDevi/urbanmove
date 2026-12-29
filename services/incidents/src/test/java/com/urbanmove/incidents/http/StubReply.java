package com.urbanmove.incidents.http;

import java.util.Map;

/** Respuesta que da un servidor de prueba. */
public record StubReply(int status, Map<String, String> headers, String body) {

    public static StubReply of(int status, String body) {
        return new StubReply(status, Map.of(), body);
    }
}
