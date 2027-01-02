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
        long iatSeconds = issuedAt.getEpochSecond();
        Date iat = Date.from(Instant.ofEpochSecond(iatSeconds));
        Date exp = Date.from(Instant.ofEpochSecond(iatSeconds + expiresInSeconds));

        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .build();

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(account.userId().value())
                .claim("roles", account.roles().toValues())
                .issueTime(iat)
                .expirationTime(exp)
                .build();

        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(new MACSigner(secretBytes));
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign JWT", e);
        }
        return new AccessToken(jwt.serialize(), TOKEN_TYPE, expiresInSeconds);
    }
}
