package com.urbanmove.identity.infrastructure.out.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;
import com.urbanmove.identity.architecture.ports.out.security.TokenIssuer;
import com.urbanmove.identity.infrastructure.security.JwtSecretPolicy;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/** Emisor de JWT HS256 compatible con `tools/dev-token/make_token.py` y los verificadores del resto de servicios. */
public final class NimbusTokenIssuer implements TokenIssuer {

    public static final String TOKEN_TYPE = "Bearer";
    public static final long DEFAULT_EXPIRES_IN_SECONDS = 28_800L;

    private final byte[] secretBytes;
    private final long expiresInSeconds;

    public NimbusTokenIssuer(String secret) {
        this(secret, DEFAULT_EXPIRES_IN_SECONDS);
    }

    public NimbusTokenIssuer(String secret, long expiresInSeconds) {
        byte[] bytes = JwtSecretPolicy.validate(secret);
        if (expiresInSeconds < 1L) {
            throw new IllegalArgumentException("expiresInSeconds must be >= 1");
        }
        this.secretBytes = bytes.clone();
        this.expiresInSeconds = expiresInSeconds;
    }

    @Override
    public AccessToken issue(ActiveAccount account, Instant issuedAt) {
        return new AccessToken(sign(claimsOf(account, issuedAt)), TOKEN_TYPE, expiresInSeconds);
    }

    /** El JWT guarda segundos enteros. */
    private JWTClaimsSet claimsOf(ActiveAccount account, Instant issuedAt) {
        Instant issued = issuedAt.truncatedTo(ChronoUnit.SECONDS);
        return new JWTClaimsSet.Builder()
                .subject(account.userId().value())
                .claim("roles", account.roles().toValues())
                .issueTime(Date.from(issued))
                .expirationTime(Date.from(issued.plusSeconds(expiresInSeconds)))
                .build();
    }

    private String sign(JWTClaimsSet claims) {
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .build();
        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(new MACSigner(secretBytes));
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign JWT", e);
        }
        return jwt.serialize();
    }
}
