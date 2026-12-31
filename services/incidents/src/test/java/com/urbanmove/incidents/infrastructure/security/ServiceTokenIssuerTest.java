package com.urbanmove.incidents.infrastructure.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.proc.SingleKeyJWSKeySelector;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.urbanmove.incidents.unit.MutableClock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Token de servicio, verificado con las mismas reglas que aplica `maintenance`. */
class ServiceTokenIssuerTest {

    private static final String SECRET = "test-only-secret-of-32-characters";

    private final Instant now = Instant.now();
    private final MutableClock clock = new MutableClock(now);
    private final ServiceTokenIssuer issuer = new ServiceTokenIssuer(new JwtSecret(SECRET), clock);

    @Test
    void theTokenHasExactlyTheClaimsOfTheContract() throws Exception {
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> expected = Map.of(
                "sub", "svc-incidents",
                "roles", List.of("admin"),
                "iat", Date.from(issuedAt),
                "exp", Date.from(issuedAt.plus(Duration.ofMinutes(15))));
        assertEquals(expected, claimsVerifiedWith(SECRET, issuer.issue()).getClaims());
    }

    @Test
    void anotherSecretDoesNotVerifyTheToken() {
        String token = issuer.issue();
        assertThrows(BadJOSEException.class, () -> claimsVerifiedWith(SECRET.toUpperCase(), token));
    }

    @Test
    void theTokenExpires() {
        clock.advance(Duration.ofMinutes(-17));
        String expired = issuer.issue();
        assertThrows(BadJOSEException.class, () -> claimsVerifiedWith(SECRET, expired));
    }

    @Test
    void eachCallSignsANewToken() {
        String first = issuer.issue();
        clock.advance(Duration.ofSeconds(1));
        assertNotEquals(first, issuer.issue());
    }

    @Test
    void theSecretIsNeverShown() {
        assertEquals("JwtSecret[REDACTED]", new JwtSecret(SECRET).toString());
        assertFalse(issuer.toString().contains(SECRET));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "private-secret-of-31-characters", "ñññññññññññññññññññññ"})
    void aShortSecretIsRejectedWithoutShowingIt(String weak) {
        var rejection = assertThrows(IllegalArgumentException.class, () -> new JwtSecret(weak));
        assertEquals("JWT_SECRET must have at least 32 characters and 32 UTF-8 bytes", rejection.getMessage());
    }

    @Test
    void thirtyTwoCharactersAreEnough() {
        assertEquals(32, new JwtSecret("a".repeat(32)).bytes().length);
    }

    private static JWTClaimsSet claimsVerifiedWith(String secret, String token) throws Exception {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new SingleKeyJWSKeySelector<>(
                JWSAlgorithm.HS256, new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(null, Set.of("sub", "exp")));
        return processor.process(token, null);
    }
}
