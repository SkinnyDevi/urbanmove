package com.urbanmove.reservations.infrastructure.http.context;

/** Contexto HTTP de la petición en curso para propagar credencial y trazabilidad sin filtrarlos en logs. */
public record RequestContext(String authorizationHeader, String correlationId) {

    @Override
    public String toString() {
        String redactedAuth = authorizationHeader == null ? "null" : "[REDACTED]";
        return "RequestContext[authorizationHeader=" + redactedAuth + ", correlationId=" + correlationId + "]";
    }
}
