package com.urbanmove.profiles.infrastructure.in.events;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.profiles.architecture.model.ParseResult;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.in.events.ApplyUserRegistered;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Capa anticorrupción que traduce sobres JSON de SQS a comandos UserRegistered validados. */
public final class EventTranslator {

    private static final String USER_REGISTERED = "UserRegistered";
    private static final String EXPECTED_SOURCE = "urbanmove.identity";
    private static final Pattern SCHEMA_VERSION_PATTERN = Pattern.compile("^1\\.\\d+\\.\\d+$");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final ObjectMapper json;

    public EventTranslator(ObjectMapper json) {
        Objects.requireNonNull(json, "json");
        this.json = json.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** Señala un mensaje JSON corrupto o que incumple el contrato AsyncAPI de UserRegistered. */
    public static final class MalformedEventException extends RuntimeException {

        public MalformedEventException(String message) {
            super(message);
        }

        public MalformedEventException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public Optional<String> extractCorrelationId(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode correlation = root.get("correlationId");
            if (correlation == null || !correlation.isTextual()) {
                return Optional.empty();
            }
            String trimmed = correlation.asText().trim();
            if (!CANONICAL_UUID.matcher(trimmed).matches()) {
                return Optional.empty();
            }
            return Optional.of(UUID.fromString(trimmed).toString());
        } catch (IOException | IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public Optional<ApplyUserRegistered.Command> translate(String body) {
        if (body == null || body.isBlank()) {
            throw new MalformedEventException("Event body must not be blank");
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (IOException e) {
            throw new MalformedEventException("Invalid JSON event body", e);
        }
        if (root == null || !root.isObject()) {
            throw new MalformedEventException("Event envelope must be a JSON object");
        }

        String eventType = requiredText(root, "eventType");
        if (!USER_REGISTERED.equals(eventType)) {
            return Optional.empty();
        }

        UUID eventId = parseUuid(requiredText(root, "eventId"), "eventId");
        parseInstant(requiredText(root, "timestamp"));
        parseUuid(requiredText(root, "correlationId"), "correlationId");

        String schemaVersion = requiredText(root, "schemaVersion");
        if (!SCHEMA_VERSION_PATTERN.matcher(schemaVersion).matches()) {
            throw new MalformedEventException("Field 'schemaVersion' must match ^1\\.\\d+\\.\\d+$");
        }

        String source = requiredText(root, "source");
        if (!EXPECTED_SOURCE.equals(source)) {
            throw new MalformedEventException(
                    "Invalid source for UserRegistered: expected '" + EXPECTED_SOURCE + "'");
        }

        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new MalformedEventException("Missing or invalid payload object");
        }

        UserId userId = parseDomain(UserId.parse(requiredText(payload, "userId")), "payload.userId");
        EmailAddress email = parseDomain(EmailAddress.parse(requiredText(payload, "email")), "payload.email");
        FullName fullName = parseDomain(FullName.parse(requiredText(payload, "fullName")), "payload.fullName");
        parseDomain(Role.parse(requiredText(payload, "role")), "payload.role");

        return Optional.of(new ApplyUserRegistered.Command(eventId, userId, email, fullName));
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new MalformedEventException("Missing or invalid field '" + field + "'");
        }
        return value.asText();
    }

    private static UUID parseUuid(String raw, String field) {
        if (!CANONICAL_UUID.matcher(raw).matches()) {
            throw new MalformedEventException("Field '" + field + "' must be a valid UUID");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new MalformedEventException("Field '" + field + "' must be a valid UUID", e);
        }
    }

    private static Instant parseInstant(String raw) {
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            throw new MalformedEventException("Field 'timestamp' must be a valid ISO-8601 instant", e);
        }
    }

    private static <T> T parseDomain(ParseResult<T> result, String field) {
        return switch (result) {
            case ParseResult.Valid<T>(T value) -> value;
            case ParseResult.Invalid<T>(String reason) ->
                    throw new MalformedEventException("Invalid field '" + field + "': " + reason);
        };
    }
}
