package com.urbanmove.profiles.infrastructure.in.http;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.urbanmove.profiles.architecture.model.ParseResult;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PatchField;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.infrastructure.in.http.ApiProblem.FieldError;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Validador estricto de cuerpos JSON y parámetros HTTP según docs/contracts/openapi/profiles.yaml. */
public final class RequestParser {

    private static final Set<String> ALLOWED_UPDATE_FIELDS = Set.of(
            "version",
            "fullName",
            "phone",
            "preferredVehicleType",
            "homeZoneId",
            "notificationsEnabled");

    private final ObjectMapper json;

    public RequestParser(ObjectMapper json) {
        Objects.requireNonNull(json, "json");
        this.json = json.copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    /** Resultado validado del cuerpo de PATCH /profiles/me. */
    public record ParsedUpdate(long expectedVersion, ProfilePatch patch) {
    }

    public ParsedUpdate parseUpdate(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw ApiProblem.validation("body", "must be a JSON object");
        }
        JsonNode root;
        try {
            root = json.readTree(rawBody);
        } catch (JsonProcessingException e) {
            throw ApiProblem.validation("body", "must be valid JSON");
        }
        if (root == null || root.getNodeType() != JsonNodeType.OBJECT) {
            throw ApiProblem.validation("body", "must be a JSON object");
        }

        List<FieldError> errors = new ArrayList<>();
        root.fieldNames().forEachRemaining(name -> {
            if (!ALLOWED_UPDATE_FIELDS.contains(name)) {
                errors.add(new FieldError(name, "unknown field"));
            }
        });

        long version = parseVersion(root, errors);
        PatchField.NonNull<FullName> fullName = parseNonNullString(root, "fullName", FullName::parse, errors);
        PatchField<PhoneNumber> phone = parseClearableString(root, "phone", PhoneNumber::parse, errors);
        PatchField<VehicleType> preferredVehicleType =
                parseClearableString(root, "preferredVehicleType", VehicleType::parse, errors);
        PatchField<ZoneId> homeZoneId = parseClearableString(root, "homeZoneId", ZoneId::parse, errors);
        PatchField.NonNull<Boolean> notificationsEnabled = parseNotificationsEnabled(root, errors);

        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }

        ProfilePatch patch = new ProfilePatch(
                fullName,
                phone,
                preferredVehicleType,
                homeZoneId,
                notificationsEnabled);
        return new ParsedUpdate(version, patch);
    }

    public UserId parseUserIdPath(String rawUserId) {
        return switch (UserId.parse(rawUserId)) {
            case ParseResult.Valid<UserId>(UserId userId) -> userId;
            case ParseResult.Invalid<UserId>(String reason) -> throw ApiProblem.validation("userId", reason);
        };
    }

    private static long parseVersion(JsonNode root, List<FieldError> errors) {
        JsonNode node = root.get("version");
        if (node == null || node.isNull()) {
            errors.add(new FieldError("version", "is required"));
            return 0L;
        }
        if (!node.isNumber()) {
            errors.add(new FieldError("version", "must be an integer"));
            return 0L;
        }
        BigDecimal decimal = node.decimalValue();
        if (decimal.stripTrailingZeros().scale() > 0) {
            errors.add(new FieldError("version", "must be an integer"));
            return 0L;
        }
        long value;
        try {
            value = decimal.longValueExact();
        } catch (ArithmeticException e) {
            errors.add(new FieldError("version", "must be a valid integer >= 1"));
            return 0L;
        }
        if (value < 1L) {
            errors.add(new FieldError("version", "must be greater than or equal to 1"));
            return 0L;
        }
        return value;
    }

    private static <T> PatchField.NonNull<T> parseNonNullString(
            JsonNode root,
            String field,
            Function<String, ParseResult<T>> parser,
            List<FieldError> errors) {
        if (!root.has(field)) {
            return PatchField.unchanged();
        }
        JsonNode node = root.get(field);
        if (node.isNull()) {
            errors.add(new FieldError(field, "must not be null"));
            return PatchField.unchanged();
        }
        if (!node.isTextual()) {
            errors.add(new FieldError(field, "must be a string"));
            return PatchField.unchanged();
        }
        return switch (parser.apply(node.asText())) {
            case ParseResult.Valid<T>(T value) -> PatchField.set(value);
            case ParseResult.Invalid<T>(String reason) -> {
                errors.add(new FieldError(field, reason));
                yield PatchField.unchanged();
            }
        };
    }

    private static <T> PatchField<T> parseClearableString(
            JsonNode root,
            String field,
            Function<String, ParseResult<T>> parser,
            List<FieldError> errors) {
        if (!root.has(field)) {
            return PatchField.unchanged();
        }
        JsonNode node = root.get(field);
        if (node.isNull()) {
            return PatchField.clear();
        }
        if (!node.isTextual()) {
            errors.add(new FieldError(field, "must be a string"));
            return PatchField.unchanged();
        }
        return switch (parser.apply(node.asText())) {
            case ParseResult.Valid<T>(T value) -> PatchField.set(value);
            case ParseResult.Invalid<T>(String reason) -> {
                errors.add(new FieldError(field, reason));
                yield PatchField.unchanged();
            }
        };
    }

    private static PatchField.NonNull<Boolean> parseNotificationsEnabled(
            JsonNode root, List<FieldError> errors) {
        String field = "notificationsEnabled";
        if (!root.has(field)) {
            return PatchField.unchanged();
        }
        JsonNode node = root.get(field);
        if (node.isNull()) {
            errors.add(new FieldError(field, "must not be null"));
            return PatchField.unchanged();
        }
        if (!node.isBoolean()) {
            errors.add(new FieldError(field, "must be a boolean"));
            return PatchField.unchanged();
        }
        return PatchField.set(node.booleanValue());
    }
}
