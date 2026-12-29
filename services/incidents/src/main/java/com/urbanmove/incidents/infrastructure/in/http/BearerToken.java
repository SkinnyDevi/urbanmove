package com.urbanmove.incidents.infrastructure.in.http;

import java.util.Optional;

/** Token recibido en la cabecera `Authorization`. */
record BearerToken(String value) {

    private static final String SCHEME = "Bearer ";

    /** Vacío si la cabecera usa otro esquema; el nombre del esquema no distingue mayúsculas (RFC 9110). */
    static Optional<BearerToken> from(String authorization) {
        return authorization.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
                ? Optional.of(new BearerToken(authorization.substring(SCHEME.length()).strip()))
                : Optional.empty();
    }

    /** Cabecera con la que se reenvía a otro servicio. */
    String authorization() {
        return SCHEME + value;
    }

    @Override
    public String toString() {
        return "BearerToken[REDACTED]";
    }
}
