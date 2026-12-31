package com.urbanmove.incidents.infrastructure.in.http;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.proc.SingleKeyJWSKeySelector;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.access.caller.ServiceCaller;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import java.text.ParseException;
import java.time.Clock;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import javax.crypto.spec.SecretKeySpec;

/** Verifica los JWT HS256 que emite `identity` y dice quién llama. */
public final class TokenVerifier {

    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    public TokenVerifier(JwtSecret secret, Clock clock) {
        processor.setJWSKeySelector(new SingleKeyJWSKeySelector<>(
                JWSAlgorithm.HS256, new SecretKeySpec(secret.bytes(), "HmacSHA256")));
        processor.setJWTClaimsSetVerifier(new CurrentClaimsVerifier(clock));
    }

    TokenVerification verify(BearerToken token) {
        try {
            JWTClaimsSet claims = processor.process(token.value(), null);
            return verificationOf(claims.getSubject(), officialRolesIn(claims));
        } catch (ParseException | BadJOSEException | JOSEException invalid) {
            return new TokenVerification.Rejected();
        }
    }

    private static TokenVerification verificationOf(String subject, Set<Role> roles) {
        if (UserId.parse(subject) instanceof Valid<UserId>(var userId)) {
            return withRoles(roles, granted -> new HumanCaller(userId, granted));
        }
        if (ServiceId.parse(subject) instanceof Valid<ServiceId>(var serviceId)) {
            return withRoles(roles, granted -> new ServiceCaller(serviceId, granted));
        }
        return new TokenVerification.Rejected();
    }

    private static TokenVerification withRoles(Set<Role> roles, Function<RoleSet, Caller> caller) {
        return roles.isEmpty()
                ? new TokenVerification.WithoutRole()
                : new TokenVerification.Authenticated(caller.apply(new RoleSet(roles)));
    }

    /** Ignora los roles que no son oficiales; falla si el claim no es una lista de textos. */
    private static Set<Role> officialRolesIn(JWTClaimsSet claims) throws ParseException {
        List<String> names = Optional.ofNullable(claims.getStringListClaim("roles")).orElse(List.of());
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (Role role : Role.values()) {
            if (names.contains(role.name().toLowerCase(Locale.ROOT))) {
                roles.add(role);
            }
        }
        return roles;
    }

    /** Resultado de verificar un token. */
    sealed interface TokenVerification {

        /** Token válido de alguien con al menos un rol oficial. */
        record Authenticated(Caller caller) implements TokenVerification {}

        /** Token válido, pero sin ningún rol oficial. */
        record WithoutRole() implements TokenVerification {}

        /** Token que no identifica a nadie. */
        record Rejected() implements TokenVerification {}
    }

    /** Token recibido en la cabecera `Authorization`. */
    record BearerToken(String value) {

        private static final String SCHEME = "Bearer ";

        /** Vacío si la cabecera usa otro esquema; el nombre del esquema no distingue mayúsculas (RFC 9110). */
        static Optional<BearerToken> from(String authorization) {
            return authorization.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
                    ? Optional.of(new BearerToken(authorization.substring(SCHEME.length()).strip()))
                    : Optional.empty();
        }

        /** Cabecera con la que se reenvía a otro servicio. */
        String authorization() {
            return SCHEME + value;
        }

        @Override
        public String toString() {
            return "BearerToken[REDACTED]";
        }
    }

    /** Exige `sub`, `exp` e `iat` y rechaza el token desde el instante en que caduca, sin margen. */
    private static final class CurrentClaimsVerifier extends DefaultJWTClaimsVerifier<SecurityContext> {

        private final Clock clock;

        CurrentClaimsVerifier(Clock clock) {
            super(null, Set.of("sub", "exp", "iat"));
            this.clock = clock;
            setMaxClockSkew(0);
        }

        @Override
        protected Date currentTime() {
            return Date.from(clock.instant());
        }
    }
}
