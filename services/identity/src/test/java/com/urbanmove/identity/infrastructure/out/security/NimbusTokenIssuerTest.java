package com.urbanmove.identity.infrastructure.out.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.proc.SingleKeyJWSKeySelector;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.out.security.TokenIssuer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

final class NimbusTokenIssuerTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";

    @Test
    void rejectsSecretsShorterThan32CharsOr32Utf8Bytes() {
        assertThrows(IllegalArgumentException.class, () -> new NimbusTokenIssuer("short-secret"));
        assertThrows(IllegalArgumentException.class, () -> new NimbusTokenIssuer("a".repeat(31)));
        // 11 caracteres '€' son 33 bytes UTF-8 pero menos de 32 caracteres: también debe rechazarse.
        assertThrows(IllegalArgumentException.class, () -> new NimbusTokenIssuer("€".repeat(11)));
    }

    @Test
    void issuesHs256JwtAcceptedByZonesJwtVerifierWithExactHeaderAndClaims() throws Exception {
        NimbusTokenIssuer issuer = new NimbusTokenIssuer(SECRET);
        Instant now = Instant.now();
        UserAccount.Active account = new UserAccount.Active(
                new UserId("usr-0007"),
                new EmailAddress("laura@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER, Role.MAINTENANCE),
                1L,
                now,
                now);

        TokenIssuer.IssuedToken issued = issuer.issue(account, now);

        assertEquals("Bearer", issued.tokenType());
        assertEquals(28_800L, issued.expiresInSeconds());

        SignedJWT parsed = SignedJWT.parse(issued.accessToken());
        assertEquals("HS256", parsed.getHeader().getAlgorithm().getName());
        assertEquals("JWT", parsed.getHeader().getType().getType());

        JWTClaimsSet claims = parsed.getJWTClaimsSet();
        assertEquals("usr-0007", claims.getSubject());
        assertEquals(List.of("user", "maintenance"), claims.getStringListClaim("roles"));
        assertEquals(now.getEpochSecond(), claims.getIssueTime().toInstant().getEpochSecond());
        assertEquals(now.getEpochSecond() + 28_800L, claims.getExpirationTime().toInstant().getEpochSecond());

        // Verifica compatibilidad exacta con el JwtVerifier de services/zones.
        ZonesJwtVerifier zonesVerifier = new ZonesJwtVerifier(SECRET);
        ZonesJwtVerifier.AuthenticatedUser verified = zonesVerifier.verify("Bearer " + issued.accessToken());
        assertEquals("usr-0007", verified.userId());
        assertEquals(Set.of(ZonesRole.USER, ZonesRole.MAINTENANCE), verified.roles());
    }

    /** Copia exacta del verificador de `services/zones` para asegurar interoperabilidad entre servicios. */
    private static final class ZonesJwtVerifier {
        record AuthenticatedUser(String userId, Set<ZonesRole> roles) {
        }

        private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

        ZonesJwtVerifier(String secret) {
            byte[] key = secret.getBytes(StandardCharsets.UTF_8);
            if (key.length < 32) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256");
            }
            processor.setJWSKeySelector(
                    new SingleKeyJWSKeySelector<>(JWSAlgorithm.HS256, new SecretKeySpec(key, "HmacSHA256")));
            processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(null, Set.of("sub", "exp")));
        }

        AuthenticatedUser verify(String authorizationHeader) {
            if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
                throw new IllegalStateException("Unauthorized");
            }
            try {
                JWTClaimsSet claims = processor.process(
                        authorizationHeader.substring("Bearer ".length()).trim(), null);
                List<String> claimed = claims.getStringListClaim("roles");
                Set<ZonesRole> roles = EnumSet.noneOf(ZonesRole.class);
                if (claimed != null) {
                    claimed.forEach(value -> ZonesRole.fromClaim(value).ifPresent(roles::add));
                }
                return new AuthenticatedUser(claims.getSubject(), roles);
            } catch (Exception e) {
                throw new IllegalStateException("Unauthorized", e);
            }
        }
    }

    private enum ZonesRole {
        USER("user"),
        MAINTENANCE("maintenance"),
        ADMIN("admin");

        private final String claim;

        ZonesRole(String claim) {
            this.claim = claim;
        }

        static Optional<ZonesRole> fromClaim(String value) {
            for (ZonesRole role : values()) {
                if (role.claim.equals(value)) {
                    return Optional.of(role);
                }
            }
            return Optional.empty();
        }
    }
}
