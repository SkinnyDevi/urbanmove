package com.urbanmove.identity.infrastructure.in.http.access;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.proc.SingleKeyJWSKeySelector;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.access.ServiceId;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.security.JwtSecretPolicy;
import java.text.ParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import javax.crypto.spec.SecretKeySpec;

/** Verificador HTTP de JWT HS256 que traduce las claims verificadas en un `Caller` (ADR-008 D7 y D8). */
public final class TokenVerifier {

    private static final String BEARER_PREFIX = "Bearer ";

    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    public TokenVerifier(String secret) {
        byte[] key = JwtSecretPolicy.validate(secret);
        processor.setJWSKeySelector(
                new SingleKeyJWSKeySelector<>(JWSAlgorithm.HS256, new SecretKeySpec(key, "HmacSHA256")));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(null, Set.of("sub", "exp")));
    }

    public Caller verify(String authorizationHeader) {
        JWTClaimsSet claims = verifyTokenClaims(authorizationHeader, "Missing or invalid JWT.");
        Subject subject = parseSubject(claims.getSubject(), "Missing or invalid JWT.");
        RoleSet roles = extractOfficialRoles(claims);

        return switch (subject) {
            case Subject.Human(UserId userId) -> new Caller.Human(userId, roles);
            case Subject.Service(ServiceId serviceId) -> new Caller.Service(serviceId, roles);
        };
    }

    public void verifyOptionalHeader(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return;
        }
        JWTClaimsSet claims = verifyTokenClaims(
                authorizationHeader, "Invalid or expired Authorization header.");
        parseSubject(claims.getSubject(), "Invalid or expired Authorization header.");
    }

    private JWTClaimsSet verifyTokenClaims(String authorizationHeader, String errorDetail) {
        if (authorizationHeader == null
                || !authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            throw ApiProblem.unauthorized(errorDetail);
        }
        String rawToken = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        if (rawToken.isEmpty()) {
            throw ApiProblem.unauthorized(errorDetail);
        }
        try {
            return processor.process(rawToken, null);
        } catch (Exception _) {
            throw ApiProblem.unauthorized(errorDetail);
        }
    }

    private static Subject parseSubject(String sub, String errorDetail) {
        if (UserId.parse(sub) instanceof ParseResult.Valid<UserId>(UserId userId)) {
            return new Subject.Human(userId);
        }
        if (ServiceId.parse(sub) instanceof ParseResult.Valid<ServiceId>(ServiceId serviceId)) {
            return new Subject.Service(serviceId);
        }
        throw ApiProblem.unauthorized(errorDetail);
    }

    private static RoleSet extractOfficialRoles(JWTClaimsSet claims) {
        List<String> claimed;
        try {
            claimed = claims.getStringListClaim("roles");
        } catch (ParseException _) {
            throw ApiProblem.unauthorized("Missing or invalid JWT.");
        }
        Set<Role> official = EnumSet.noneOf(Role.class);
        if (claimed != null) {
            for (String value : claimed) {
                if (Role.parse(value) instanceof ParseResult.Valid<Role>(Role role)) {
                    official.add(role);
                }
            }
        }
        if (official.isEmpty()) {
            throw ApiProblem.forbidden("Token does not contain any valid UrbanMove role.");
        }
        return new RoleSet(official);
    }

    private sealed interface Subject {
        record Human(UserId userId) implements Subject {}

        record Service(ServiceId serviceId) implements Subject {}
    }
}
