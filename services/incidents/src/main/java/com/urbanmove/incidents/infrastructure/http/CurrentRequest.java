package com.urbanmove.incidents.infrastructure.http;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Contexto de la petición que atiende cada hilo, desde que se conoce al usuario hasta que se responde. */
public final class CurrentRequest implements Supplier<CurrentRequest.RequestContext> {

    private final ThreadLocal<RequestContext> context = new ThreadLocal<>();

    public void begin(RequestContext request) {
        context.set(request);
    }

    @Override
    public RequestContext get() {
        return Optional.ofNullable(context.get())
                .orElseThrow(() -> new IllegalStateException("No authenticated request in this thread"));
    }

    public void end() {
        context.remove();
    }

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
}
