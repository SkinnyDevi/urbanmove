package com.urbanmove.incidents.infrastructure.in.http;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** JWT de prueba, firmado de verdad; cada variante parte de uno válido durante una hora. */
public record Tokens(Map<String, Object> claims, JWSAlgorithm algorithm, String secret) {

    /** Secreto de prueba, sin ningún uso fuera de los tests. */
    public static final JwtSecret SECRET = new JwtSecret("test-only-secret-of-32-characters");

    public static Tokens valid(String subject, String... roles) {
        Instant now = Instant.now();
        return new Tokens(
                Map.of(
                        "sub", subject,
                        "roles", List.of(roles),
                        "iat", Date.from(now),
                        "exp", Date.from(now.plusSeconds(3_600))),
                JWSAlgorithm.HS256,
                SECRET.value());
    }

    public static String of(String subject, String... roles) {
        return valid(subject, roles).signed();
    }

    public Tokens with(String claim, Object value) {
        Map<String, Object> changed = new HashMap<>(claims);
        changed.put(claim, value);
        return new Tokens(changed, algorithm, secret);
    }

    public Tokens without(String claim) {
        Map<String, Object> changed = new HashMap<>(claims);
        changed.remove(claim);
        return new Tokens(changed, algorithm, secret);
    }

    public Tokens signedWith(JWSAlgorithm newAlgorithm, String newSecret) {
        return new Tokens(claims, newAlgorithm, newSecret);
    }

    public String signed() {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
        claims.forEach(builder::claim);
        SignedJWT token = new SignedJWT(new JWSHeader(algorithm), builder.serializeNullClaims(true).build());
        try {
            token.sign(new MACSigner(secret));
        } catch (JOSEException failure) {
            throw new IllegalStateException("Cannot sign the test token", failure);
        }
        return token.serialize();
    }
}
