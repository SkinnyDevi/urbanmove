package com.urbanmove.identity.infrastructure.in.http.parsing;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.access.ParseRolesResult;
import com.urbanmove.identity.architecture.model.access.RoleListParser;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validador estricto de cuerpos JSON, cabeceras y parámetros de ruta que acumula todos los errores. */
public final class RequestParser {

    private static final Set<String> REGISTER_FIELDS = Set.of("email", "password", "fullName");
    private static final Set<String> LOGIN_FIELDS = Set.of("email", "password");
    private static final Set<String> UPDATE_ROLES_FIELDS = Set.of("roles");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public RequestParser(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json")
                .copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    public ParsedRegister parseRegister(String rawBody, String idempotencyKeyHeader) {
        FieldErrors errors = new FieldErrors();
        Optional<UUID> idempotencyKey = errors.collect(parseIdempotencyKey(idempotencyKeyHeader), "Idempotency-Key");
        Optional<JsonBody> body = JsonBody.read(json, rawBody, REGISTER_FIELDS, errors);
        Optional<EmailAddress> email = body.flatMap(b -> b.requiredText("email", EmailAddress::parse));
        Optional<NewPassword> password = body.flatMap(b -> b.requiredText("password", NewPassword::parse));
        Optional<FullName> fullName = body.flatMap(b -> b.requiredText("fullName", FullName::parse));
        errors.throwIfAny();
        return new ParsedRegister(
                email.orElseThrow(), password.orElseThrow(), fullName.orElseThrow(), idempotencyKey.orElseThrow());
    }

    public ParsedLogin parseLogin(String rawBody) {
        FieldErrors errors = new FieldErrors();
        Optional<JsonBody> body = JsonBody.read(json, rawBody, LOGIN_FIELDS, errors);
        Optional<EmailAddress> email = body.flatMap(b -> b.requiredText("email", EmailAddress::parse));
        Optional<RawPassword> password = body.flatMap(b -> b.requiredText("password", RawPassword::parse));
        errors.throwIfAny();
        return new ParsedLogin(email.orElseThrow(), password.orElseThrow());
    }

    public RoleSet parseUpdateUserRoles(String rawBody) {
        FieldErrors errors = new FieldErrors();
        Optional<RoleSet> roles = JsonBody.read(json, rawBody, UPDATE_ROLES_FIELDS, errors)
                .flatMap(body -> body.requiredTexts("roles"))
                .flatMap(rawRoles -> collectRoles(rawRoles, errors));
        errors.throwIfAny();
        return roles.orElseThrow();
    }

    public UserId parseUserId(String rawUserId) {
        FieldErrors errors = new FieldErrors();
        Optional<UserId> userId = errors.collect(UserId.parse(rawUserId), "userId");
        errors.throwIfAny();
        return userId.orElseThrow();
    }

    private static Optional<RoleSet> collectRoles(List<String> rawRoles, FieldErrors errors) {
        return switch (RoleListParser.parse(rawRoles)) {
            case ParseRolesResult.Valid(var roles) -> Optional.of(roles);
            case ParseRolesResult.InvalidList(var reason) -> {
                errors.add("roles", reason);
                yield Optional.empty();
            }
            case ParseRolesResult.InvalidItems(var itemErrors) -> {
                itemErrors.forEach(error -> errors.add("roles[" + error.index() + "]", error.reason()));
                yield Optional.empty();
            }
        };
    }

    private static ParseResult<UUID> parseIdempotencyKey(String header) {
        if (header == null || header.isBlank()) {
            return new ParseResult.Invalid<>("is required");
        }
        String trimmed = header.trim();
        return CANONICAL_UUID.matcher(trimmed).matches()
                ? new ParseResult.Valid<>(UUID.fromString(trimmed))
                : new ParseResult.Invalid<>("must be a valid UUID");
    }

    /** Petición validada de `POST /auth/register`. */
    public record ParsedRegister(EmailAddress email, NewPassword password, FullName fullName, UUID idempotencyKey) {}

    /** Petición validada de `POST /auth/login`. */
    public record ParsedLogin(EmailAddress email, RawPassword password) {}
}
