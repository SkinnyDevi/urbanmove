package com.urbanmove.incidents.infrastructure.http;

import java.util.Optional;
import java.util.function.Supplier;

/** Contexto de la petición que atiende cada hilo, desde que se conoce al usuario hasta que se responde. */
public final class CurrentRequest implements Supplier<RequestContext> {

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
}
