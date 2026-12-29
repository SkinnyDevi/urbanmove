package com.urbanmove.incidents.infrastructure.http;

import java.util.Objects;
import java.util.UUID;

/** Credencial y correlationId de la petición en curso, para reenviarlos a otro servicio. */
public record RequestContext(String authorization, UUID correlationId) {

    public RequestContext {
        Objects.requireNonNull(authorization, "authorization");
        Objects.requireNonNull(correlationId, "correlationId");
    }

    @Override
    public String toString() {
        return "RequestContext[authorization=[REDACTED], correlationId=" + correlationId + "]";
    }
}
