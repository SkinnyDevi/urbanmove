package com.urbanmove.identity.architecture.ports.out.security;

import com.urbanmove.identity.architecture.model.account.UserAccount;

import java.time.Instant;

/** Puerto de salida para emitir tokens JWT de acceso para cuentas activas. */
public interface TokenIssuer {

    IssuedToken issue(UserAccount.Active account, Instant issuedAt);

    /** Token de acceso emitido con su esquema y tiempo de validez en segundos. */
    record IssuedToken(String accessToken, String tokenType, long expiresInSeconds) {

        @Override
        public String toString() {
            return "IssuedToken[tokenType=" + tokenType
                    + ", expiresInSeconds=" + expiresInSeconds
                    + ", accessToken=REDACTED]";
        }
    }
}
