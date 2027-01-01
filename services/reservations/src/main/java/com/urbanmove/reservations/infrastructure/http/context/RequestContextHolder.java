package com.urbanmove.reservations.infrastructure.http.context;

import java.util.function.Supplier;

/** Contenedor por hilo del contexto HTTP síncrono usado para propagar cabeceras hacia availability. */
public final class RequestContextHolder implements Supplier<RequestContext> {

    private final ThreadLocal<RequestContext> current = new ThreadLocal<>();

    public void set(RequestContext context) {
        if (context == null) {
            current.remove();
        } else {
            current.set(context);
        }
    }

    @Override
    public RequestContext get() {
        return current.get();
    }

    public void clear() {
        current.remove();
    }
}
