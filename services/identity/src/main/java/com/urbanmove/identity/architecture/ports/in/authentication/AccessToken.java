package com.urbanmove.identity.architecture.ports.in.authentication;

/** Token de acceso emitido, oculto en `toString`, con su esquema y su validez en segundos. */
public record AccessToken(String accessToken, String tokenType, long expiresInSeconds) {

    @Override
    public String toString() {
        return "AccessToken[tokenType=" + tokenType
                + ", expiresInSeconds=" + expiresInSeconds
                + ", accessToken=REDACTED]";
    }
}
