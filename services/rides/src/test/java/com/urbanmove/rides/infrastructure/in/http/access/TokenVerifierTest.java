package com.urbanmove.rides.infrastructure.in.http.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.access.ServiceId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.infrastructure.in.http.answer.ApiProblem;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tests unitarios de TokenVerifier: firma HS256, caducidad, formato de sub y roles oficiales (ADR-008 D7). */
final class TokenVerifierTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private static final String OTHER_SECRET = "another-secret-with-at-least-32-bytes!!!!";

    private final TokenVerifier verifier = new TokenVerifier(SECRET);

    @Test
    void verifiesValidHumanAndServiceTokens() throws Exception {
        String humanJwt = sign("usr-0007", List.of("user"), Instant.now().plusSeconds(300), SECRET);
        Caller humanCaller = verifier.verify("Bearer " + humanJwt);
        Caller.Human human = assertInstanceOf(Caller.Human.class, humanCaller);
        assertEquals(new UserId("usr-0007"), human.userId());
        assertEquals(Set.of(Role.USER), human.roles().values());

        String serviceJwt = sign("svc-reservations", List.of("admin"), Instant.now().plusSeconds(300), SECRET);
        Caller serviceCaller = verifier.verify("Bearer " + serviceJwt);
        Caller.Service service = assertInstanceOf(Caller.Service.class, serviceCaller);
        assertEquals(new ServiceId("svc-reservations"), service.serviceId());
        assertEquals(Role.ADMIN, service.roles().values().iterator().next());

        // Case-insensitive Bearer scheme per RFC 7235.
        assertInstanceOf(Caller.Human.class, verifier.verify("bearer " + humanJwt));
        assertInstanceOf(Caller.Human.class, verifier.verify("BEARER " + humanJwt));
    }

    @Test
    void rejectsMissingInvalidExpiredOrBadSubjectTokensWith401() throws Exception {
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ApiProblem.class, () -> verifier.verify(null)).status());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ApiProblem.class, () -> verifier.verify("Basic abc")).status());

        String badSignature = sign("usr-0007", List.of("user"), Instant.now().plusSeconds(300), OTHER_SECRET);
        assertEquals(
                HttpStatus.UNAUTHORIZED,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + badSignature)).status());

        String expired = sign("usr-0007", List.of("user"), Instant.now().minusSeconds(120), SECRET);
        assertEquals(
                HttpStatus.UNAUTHORIZED,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + expired)).status());

        String invalidSub = sign("unknown-subject", List.of("user"), Instant.now().plusSeconds(300), SECRET);
        assertEquals(
                HttpStatus.UNAUTHORIZED,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + invalidSub)).status());
    }

    @Test
    void rejectsTokenWithoutIssuedAtWith401() throws Exception {
        JWTClaimsSet withoutIssuedAt = new JWTClaimsSet.Builder()
                .subject("usr-0007")
                .claim("roles", List.of("user"))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        String token = sign(withoutIssuedAt, SECRET);
        assertEquals(
                HttpStatus.UNAUTHORIZED,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + token)).status());
    }

    @Test
    void rejectsValidTokenWithZeroOfficialRolesWith403() throws Exception {
        String unknownRoleOnly = sign("usr-0007", List.of("guest"), Instant.now().plusSeconds(300), SECRET);
        ApiProblem unknownProblem =
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + unknownRoleOnly));
        assertEquals(HttpStatus.FORBIDDEN, unknownProblem.status());
        assertEquals("/problems/forbidden", unknownProblem.type());

        String emptyRoles = sign("usr-0007", List.of(), Instant.now().plusSeconds(300), SECRET);
        assertEquals(
                HttpStatus.FORBIDDEN,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + emptyRoles)).status());
    }

    @Test
    void rejectsJwtSecretShorterThan32CharactersWithIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> new TokenVerifier("short-secret"));
    }

    private static String sign(String subject, List<String> roles, Instant expiresAt, String secret)
            throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .claim("roles", roles)
                .issueTime(new Date())
                .expirationTime(Date.from(expiresAt))
                .build();
        return sign(claims, secret);
    }

    private static String sign(JWTClaimsSet claims, String secret) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}
