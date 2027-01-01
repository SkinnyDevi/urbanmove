package com.urbanmove.reservations.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.access.ServiceId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.reservations.infrastructure.in.http.answer.ApiProblem;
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

        // Token sin claim obligatoria iat (common.yaml) debe rechazarse con 401
        JWTClaimsSet withoutIat = new JWTClaimsSet.Builder()
                .subject("usr-0007")
                .claim("roles", List.of("user"))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwtWithoutIat = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), withoutIat);
        jwtWithoutIat.sign(new MACSigner(SECRET.getBytes(StandardCharsets.UTF_8)));
        assertEquals(
                HttpStatus.UNAUTHORIZED,
                assertThrows(ApiProblem.class, () -> verifier.verify("Bearer " + jwtWithoutIat.serialize())).status());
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
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}
