package com.urbanmove.reservationexpiration.infrastructure.http;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.reservationexpiration.infrastructure.security.JwtSecretPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/** Emisor de JWT de servicio HS256 recién firmado en cada invocación (rol admin). */
public final class ServiceTokenIssuer {
    private static final Duration TTL = Duration.ofMinutes(15);

    private final MACSigner signer;
    private final String subject;
    private final Clock clock;

    public ServiceTokenIssuer(String secret, String subject, Clock clock) {
        byte[] keyBytes = JwtSecretPolicy.validate(secret);
        try {
            this.signer = new MACSigner(keyBytes);
        } catch (JOSEException e) {
            throw new IllegalArgumentException("JWT_SECRET must have at least 32 bytes", e);
        }
        this.subject = Objects.requireNonNull(subject, "subject");
        if (this.subject.isBlank()) {
            throw new IllegalArgumentException("subject must not be blank");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Firma un JWT HS256 fresco usando el reloj inyectado y devuelve el encabezado Bearer. */
    public String issue() {
        Instant now = Instant.ofEpochSecond(clock.instant().getEpochSecond());
        Instant expiresAt = now.plus(TTL);

        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .build();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .claim("roles", List.of("admin"))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt))
                .build();

        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign the service token", e);
        }
        return "Bearer " + jwt.serialize();
    }

    @Override
    public String toString() {
        return "ServiceTokenIssuer[subject=" + subject + "]";
    }
}
