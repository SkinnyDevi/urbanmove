package com.urbanmove.reservationexpiration.infrastructure.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceTokenIssuerTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";

    @Test
    void issuesSignedHs256BearerTokenWithExpectedClaims() throws Exception {
        Instant now = Instant.parse("2026-12-07T11:00:00Z");
        MutableClock clock = new MutableClock(now);
        ServiceTokenIssuer issuer = new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, clock);

        String header = issuer.issue();
        assertTrue(header.startsWith("Bearer "));
        SignedJWT jwt = SignedJWT.parse(header.substring("Bearer ".length()));

        assertEquals(JWSAlgorithm.HS256, jwt.getHeader().getAlgorithm());
        assertTrue(jwt.verify(new MACVerifier(SECRET.getBytes(StandardCharsets.UTF_8))));

        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertEquals("svc-reservation-expiration", claims.getSubject());
        assertEquals(List.of("admin"), claims.getStringListClaim("roles"));
        assertEquals(now, claims.getIssueTime().toInstant());
        assertEquals(Duration.ofMinutes(15), Duration.between(
                claims.getIssueTime().toInstant(),
                claims.getExpirationTime().toInstant()));
    }

    @Test
    void issuesFreshTokenWhenClockAdvances() throws Exception {
        Instant t0 = Instant.parse("2026-12-07T11:00:00Z");
        MutableClock clock = new MutableClock(t0);
        ServiceTokenIssuer issuer = new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, clock);

        String first = issuer.issue();
        clock.advance(Duration.ofSeconds(1));
        String second = issuer.issue();

        assertNotEquals(first, second);
        JWTClaimsSet secondClaims = SignedJWT.parse(second.substring("Bearer ".length())).getJWTClaimsSet();
        assertEquals(t0.plusSeconds(1), secondClaims.getIssueTime().toInstant());
        assertEquals(t0.plusSeconds(1).plus(Duration.ofMinutes(15)), secondClaims.getExpirationTime().toInstant());
    }

    @Test
    void rejectsSecretShorterThan32Bytes() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-07T11:00:00Z"), ZoneOffset.UTC);

        assertThrows(IllegalArgumentException.class,
                () -> new ServiceTokenIssuer("short-secret", LambdaConfig.SERVICE_SUBJECT, clock));
        assertThrows(IllegalArgumentException.class,
                () -> new ServiceTokenIssuer(null, LambdaConfig.SERVICE_SUBJECT, clock));
    }

    @Test
    void toStringDoesNotExposeSecret() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-07T11:00:00Z"), ZoneOffset.UTC);
        ServiceTokenIssuer issuer = new ServiceTokenIssuer(SECRET, LambdaConfig.SERVICE_SUBJECT, clock);

        assertFalse(issuer.toString().contains(SECRET));
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
