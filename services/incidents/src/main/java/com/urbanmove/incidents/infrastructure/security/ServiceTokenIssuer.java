package com.urbanmove.incidents.infrastructure.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/** Firma los tokens con los que este servicio se identifica ante los demás. */
public final class ServiceTokenIssuer {

    private static final String SUBJECT = "svc-incidents";
    private static final List<String> ROLES = List.of("admin");
    private static final Duration LIFETIME = Duration.ofMinutes(15);

    private final JwtSecret secret;
    private final Clock clock;

    public ServiceTokenIssuer(JwtSecret secret, Clock clock) {
        this.secret = Objects.requireNonNull(secret, "secret");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Firma un token nuevo, válido desde ahora. */
    public String issue() {
        SignedJWT token = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(),
                claimsFrom(clock.instant()));
        try {
            token.sign(new MACSigner(secret.bytes()));
        } catch (JOSEException failure) {
            throw new IllegalStateException("Cannot sign the service token", failure);
        }
        return token.serialize();
    }

    private static JWTClaimsSet claimsFrom(Instant now) {
        return new JWTClaimsSet.Builder()
                .subject(SUBJECT)
                .claim("roles", ROLES)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(LIFETIME)))
                .build();
    }
}
