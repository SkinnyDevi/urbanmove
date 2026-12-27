package com.urbanmove.identity.infrastructure.in.http;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validador estricto de cuerpos JSON, cabeceras y parámetros HTTP que acumula todos los errores. */
public final class RequestParser {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;

    private static final Set<String> REGISTER_FIELDS = Set.of("email", "password", "fullName");
    private static final Set<String> LOGIN_FIELDS = Set.of("email", "password");
    private static final Set<String> UPDATE_ROLES_FIELDS = Set.of("roles");
    static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public RequestParser(ObjectMapper json) {
        this.json = Objects.requireNonNull(json, "json")
                .copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    public ParsedRegister parseRegister(String rawBody, String idempotencyKeyHeader) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        UUID idempotencyKey = parseRequiredUuid(idempotencyKeyHeader, "Idempotency-Key", errors);

        ObjectNode object = tryParseObject(rawBody, errors);
        EmailAddress email = null;
        NewPassword password = null;
        FullName fullName = null;

        if (object != null) {
            checkUnknownFields(object, REGISTER_FIELDS, errors);
            email = parseStringField(object, "email", EmailAddress::parse, errors);
            password = parseStringField(object, "password", NewPassword::parse, errors);
            fullName = parseStringField(object, "fullName", FullName::parse, errors);
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedRegister(email, password, fullName, idempotencyKey);
    }

    public ParsedLogin parseLogin(String rawBody) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        ObjectNode object = tryParseObject(rawBody, errors);
        EmailAddress email = null;
        RawPassword password = null;

        if (object != null) {
            checkUnknownFields(object, LOGIN_FIELDS, errors);
            email = parseStringField(object, "email", EmailAddress::parse, errors);
            password = parseStringField(object, "password", RawPassword::parse, errors);
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedLogin(email, password);
    }

    public RoleSet parseUpdateUserRoles(String rawBody) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();
        ObjectNode object = tryParseObject(rawBody, errors);
        RoleSet roleSet = null;

        if (object != null) {
            checkUnknownFields(object, UPDATE_ROLES_FIELDS, errors);
            JsonNode rolesNode = object.get("roles");
            if (rolesNode == null || rolesNode.isNull()) {
                errors.add(new ApiProblem.FieldError("roles", "is required"));
            } else if (!rolesNode.isArray()) {
                errors.add(new ApiProblem.FieldError("roles", "must be an array of strings"));
            } else {
                List<String> rawRoles = new ArrayList<>(rolesNode.size());
                for (JsonNode element : rolesNode) {
                    rawRoles.add(element.isTextual() ? element.asText() : null);
                }
                switch (RoleSet.parse(rawRoles)) {
                    case RoleSet.ParseRolesResult.Valid valid -> roleSet = valid.value();
                    case RoleSet.ParseRolesResult.Invalid invalid -> {
                        for (RoleSet.ItemError itemError : invalid.errors()) {
                            String field = itemError.index() < 0
                                    ? "roles"
                                    : "roles[" + itemError.index() + "]";
                            errors.add(new ApiProblem.FieldError(field, itemError.reason()));
                        }
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return roleSet;
    }

    public UserId parseUserId(String rawUserId) {
        return switch (UserId.parse(rawUserId)) {
            case ParseResult.Valid<UserId> valid -> valid.value();
            case ParseResult.Invalid<UserId> invalid -> throw ApiProblem.validation("userId", invalid.reason());
        };
    }

    public ParsedListUsersQuery parseListUsersQuery(
            String roleParam, String statusParam, String limitParam, String cursorParam) {
        List<ApiProblem.FieldError> errors = new ArrayList<>();

        Optional<Role> role = Optional.empty();
        if (roleParam != null) {
            switch (Role.parse(roleParam)) {
                case ParseResult.Valid<Role> valid -> role = Optional.of(valid.value());
                case ParseResult.Invalid<Role> invalid -> errors.add(new ApiProblem.FieldError("role", invalid.reason()));
            }
        }

        Optional<ListUsers.AccountStateFilter> status = Optional.empty();
        if (statusParam != null) {
            switch (statusParam) {
                case "ACTIVE" -> status = Optional.of(ListUsers.AccountStateFilter.ACTIVE);
                case "DELETED" -> status = Optional.of(ListUsers.AccountStateFilter.DELETED);
                default -> errors.add(new ApiProblem.FieldError("status", "must be one of: ACTIVE, DELETED"));
            }
        }

        int limit = DEFAULT_LIMIT;
        if (limitParam != null) {
            try {
                limit = Integer.parseInt(limitParam.trim());
                if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
                    errors.add(new ApiProblem.FieldError(
                            "limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT));
                }
            } catch (NumberFormatException e) {
                errors.add(new ApiProblem.FieldError(
                        "limit", "must be an integer between " + MIN_LIMIT + " and " + MAX_LIMIT));
            }
        }

        Optional<String> cursor = Optional.empty();
        if (cursorParam != null) {
            if (cursorParam.isBlank()) {
                errors.add(new ApiProblem.FieldError("cursor", "must not be blank"));
            } else {
                cursor = Optional.of(cursorParam);
            }
        }

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return new ParsedListUsersQuery(role, status, limit, cursor);
    }

    private ObjectNode tryParseObject(String rawBody, List<ApiProblem.FieldError> errors) {
        if (rawBody == null || rawBody.isBlank()) {
            errors.add(new ApiProblem.FieldError("body", "must be a JSON object"));
            return null;
        }
        try {
            JsonNode node = json.readTree(rawBody);
            if (node == null || !node.isObject()) {
                errors.add(new ApiProblem.FieldError("body", "must be a JSON object"));
                return null;
            }
            return (ObjectNode) node;
        } catch (JsonProcessingException e) {
            errors.add(new ApiProblem.FieldError("body", "must be valid JSON"));
            return null;
        }
    }

    private static void checkUnknownFields(
            ObjectNode object, Set<String> allowed, List<ApiProblem.FieldError> errors) {
        Iterator<String> fieldNames = object.fieldNames();
        while (fieldNames.hasNext()) {
            String field = fieldNames.next();
            if (!allowed.contains(field)) {
                errors.add(new ApiProblem.FieldError(field, "unknown field"));
            }
        }
    }

    private static <T> T parseStringField(
            ObjectNode object,
            String field,
            java.util.function.Function<String, ParseResult<T>> parser,
            List<ApiProblem.FieldError> errors) {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            errors.add(new ApiProblem.FieldError(field, "is required"));
            return null;
        }
        if (!node.isTextual()) {
            errors.add(new ApiProblem.FieldError(field, "must be a string"));
            return null;
        }
        return switch (parser.apply(node.asText())) {
            case ParseResult.Valid<T> valid -> valid.value();
            case ParseResult.Invalid<T> invalid -> {
                errors.add(new ApiProblem.FieldError(field, invalid.reason()));
                yield null;
            }
        };
    }

    private static UUID parseRequiredUuid(
            String raw, String field, List<ApiProblem.FieldError> errors) {
        if (raw == null || raw.isBlank()) {
            errors.add(new ApiProblem.FieldError(field, "is required"));
            return null;
        }
        String trimmed = raw.trim();
        if (!CANONICAL_UUID.matcher(trimmed).matches()) {
            errors.add(new ApiProblem.FieldError(field, "must be a valid UUID"));
            return null;
        }
        return UUID.fromString(trimmed);
    }

    /** Petición de registro validada con la contraseña oculta en `toString`. */
    public record ParsedRegister(
            EmailAddress email,
            NewPassword password,
            FullName fullName,
            UUID idempotencyKey) {

        @Override
        public String toString() {
            return "ParsedRegister[email=" + email
                    + ", password=REDACTED"
                    + ", fullName=" + fullName
                    + ", idempotencyKey=" + idempotencyKey + "]";
        }
    }

    /** Petición de login validada con la contraseña oculta en `toString`. */
    public record ParsedLogin(EmailAddress email, RawPassword password) {

        @Override
        public String toString() {
            return "ParsedLogin[email=" + email + ", password=REDACTED]";
        }
    }

    /** Parámetros validados de `GET /users`. */
    public record ParsedListUsersQuery(
            Optional<Role> role,
            Optional<ListUsers.AccountStateFilter> status,
            int limit,
            Optional<String> cursor) {
    }
}
