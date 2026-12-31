package com.urbanmove.incidents.infrastructure.in.http;

import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.access.caller.ServiceCaller;
import com.urbanmove.incidents.infrastructure.in.http.TokenVerifier.BearerToken;
import com.urbanmove.incidents.infrastructure.in.http.TokenVerifier.TokenVerification;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import com.urbanmove.incidents.unit.MutableClock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Qué token identifica a quién, y cuáles no identifican a nadie. */
class TokenVerifierTest {

    private static final TokenVerification REJECTED = new TokenVerification.Rejected();
    private static final Tokens VALID = Tokens.valid("usr-0007", "user")
            .with("iat", Date.from(T0))
            .with("exp", Date.from(T0.plusSeconds(60)));

    private final MutableClock clock = new MutableClock(T0);
    private final TokenVerifier verifier = new TokenVerifier(Tokens.SECRET, clock);

    @Test
    void aUserAndAServiceAreIdentifiedWithTheirRoles() {
        RoleSet both = RoleSet.of(Role.USER, Role.ADMIN);
        assertEquals(
                new TokenVerification.Authenticated(new HumanCaller(new UserId("usr-0007"), both)),
                verify(VALID.with("roles", List.of("admin", "unknown", "user"))));
        assertEquals(
                new TokenVerification.Authenticated(new ServiceCaller(new ServiceId("svc-rides"), both)),
                verify(VALID.with("sub", "svc-rides").with("roles", List.of("admin", "user"))));
    }

    @Test
    void theTokenExpiresExactlyAtItsTime() {
        clock.advance(Duration.ofSeconds(60).minusMillis(1));
        assertEquals(TokenVerification.Authenticated.class, verify(VALID).getClass());
        clock.advance(Duration.ofMillis(1));
        assertEquals(REJECTED, verify(VALID));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sub", "exp", "iat"})
    void eachRequiredClaimMustBePresent(String claim) {
        assertEquals(REJECTED, verify(VALID.without(claim)));
    }

    @ParameterizedTest
    @MethodSource("unreadableClaims")
    void anUnreadableClaimRejectsTheToken(String claim, Object value) {
        assertEquals(REJECTED, verify(VALID.with(claim, value)));
    }

    private static Stream<Arguments> unreadableClaims() {
        return Stream.of(
                arguments("sub", ""),
                arguments("sub", "veh-0042"),
                arguments("sub", "usr-"),
                arguments("sub", "usr-0007 "),
                arguments("sub", 7),
                arguments("exp", "tomorrow"),
                arguments("iat", "yesterday"),
                arguments("roles", "user"),
                arguments("roles", 7),
                arguments("roles", List.of(7)),
                arguments("roles", List.of("user", 7)),
                arguments("roles", Map.of("user", true)));
    }

    @ParameterizedTest
    @MethodSource("rolesWithoutAnyOfficialOne")
    void aTokenWithoutOfficialRolesIsValidButHasNoRole(List<String> roles) {
        assertEquals(new TokenVerification.WithoutRole(), verify(VALID.with("roles", roles)));
        assertEquals(new TokenVerification.WithoutRole(), verify(VALID.without("roles")));
        assertEquals(REJECTED, verify(VALID.with("roles", roles).with("sub", "nobody")));
    }

    private static Stream<List<String>> rolesWithoutAnyOfficialOne() {
        return Stream.of(List.of(), List.of("USER"), List.of("root", ""), Arrays.asList((String) null));
    }

    @Test
    void onlyTheExpectedSignatureIsAccepted() {
        String longSecret = "another-test-only-secret-of-more-than-sixty-four-characters-for-hs512";
        assertEquals(REJECTED, verify(VALID.signedWith(JWSAlgorithm.HS256, longSecret)));
        TokenVerifier longVerifier = new TokenVerifier(new JwtSecret(longSecret), clock);
        for (JWSAlgorithm algorithm : List.of(JWSAlgorithm.HS384, JWSAlgorithm.HS512)) {
            assertEquals(
                    REJECTED,
                    longVerifier.verify(new BearerToken(VALID.signedWith(algorithm, longSecret).signed())));
        }
    }

    @Test
    void anUnsignedOrChangedTokenIsRejected() {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder();
        VALID.claims().forEach(claims::claim);
        assertEquals(REJECTED, verifier.verify(new BearerToken(new PlainJWT(claims.build()).serialize())));
        String[] user = VALID.signed().split("\\.");
        String[] admin = VALID.with("roles", List.of("admin")).signed().split("\\.");
        assertEquals(REJECTED, verifier.verify(new BearerToken(user[0] + "." + admin[1] + "." + user[2])));
        for (String broken : List.of("", ".", "..", "a.b.c", "é.é.é", user[0] + "." + user[1] + ".")) {
            assertEquals(REJECTED, verifier.verify(new BearerToken(broken)));
        }
    }

    @Test
    void theBearerSchemeIsRequiredInAnyCase() {
        assertEquals(Optional.of(new BearerToken("abc")), BearerToken.from("Bearer abc"));
        assertEquals(Optional.of(new BearerToken("abc")), BearerToken.from("bearer  abc"));
        for (String other : List.of("", "abc", "Bearerabc", "Basic abc", "Bearer")) {
            assertEquals(Optional.empty(), BearerToken.from(other));
        }
        assertEquals("Bearer abc", new BearerToken("abc").authorization());
        assertFalse(new BearerToken("private").toString().contains("private"));
    }

    private TokenVerification verify(Tokens token) {
        return verifier.verify(new BearerToken(token.signed()));
    }
}
