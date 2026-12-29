package com.urbanmove.incidents.infrastructure.security;

import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import java.time.Clock;
import java.util.Date;
import java.util.Set;

/** Exige `sub`, `exp` e `iat` y rechaza el token desde el instante en que caduca, sin margen. */
final class CurrentClaimsVerifier extends DefaultJWTClaimsVerifier<SecurityContext> {

    private final Clock clock;

    CurrentClaimsVerifier(Clock clock) {
        super(null, Set.of("sub", "exp", "iat"));
        this.clock = clock;
        setMaxClockSkew(0);
    }

    @Override
    protected Date currentTime() {
        return Date.from(clock.instant());
    }
}
