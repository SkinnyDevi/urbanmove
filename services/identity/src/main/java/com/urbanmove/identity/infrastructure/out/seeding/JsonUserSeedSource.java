package com.urbanmove.identity.infrastructure.out.seeding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.access.ParseRolesResult;
import com.urbanmove.identity.architecture.model.access.RoleListParser;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Lee las cuentas de demostración desde classpath o fichero JSON, sin contraseñas embebidas. */
public final class JsonUserSeedSource implements UserSeedSource {

    private static final Set<String> ALLOWED_FIELDS = Set.of("userId", "email", "fullName", "roles");

    private final String location;
    private final ObjectMapper json;

    public JsonUserSeedSource(String location, ObjectMapper json) {
        this.location = Objects.requireNonNull(location, "location");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public List<SeedUser> load() {
        JsonNode root;
        try (InputStream in = open()) {
            root = json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read user seed " + location, e);
        }
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("User seed must be a JSON array: " + location);
        }

        List<SeedUser> users = new ArrayList<>();
        for (int index = 0; index < root.size(); index++) {
            JsonNode node = root.get(index);
            users.add(parseSeedUser(node, index));
        }
        return List.copyOf(users);
    }

    private SeedUser parseSeedUser(JsonNode node, int index) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Seed entry [" + index + "] must be a JSON object");
        }
        Iterator<String> fieldNames = node.fieldNames();
        while (fieldNames.hasNext()) {
            String field = fieldNames.next();
            if (!ALLOWED_FIELDS.contains(field)) {
                throw new IllegalArgumentException(
                        "Seed entry [" + index + "] contains forbidden or unknown field '" + field + "'");
            }
        }

        UserId userId = requireValid(UserId.parse(requiredText(node, "userId", index)), "userId", index);
        EmailAddress email = requireValid(EmailAddress.parse(requiredText(node, "email", index)), "email", index);
        FullName fullName = requireValid(FullName.parse(requiredText(node, "fullName", index)), "fullName", index);
        RoleSet roles = parseRoles(node.get("roles"), index);

        return new SeedUser(userId, email, fullName, roles);
    }

    private static RoleSet parseRoles(JsonNode rolesNode, int index) {
        if (rolesNode == null || !rolesNode.isArray()) {
            throw new IllegalArgumentException("Seed entry [" + index + "] field 'roles' must be a JSON array");
        }
        List<String> rawRoles = new ArrayList<>(rolesNode.size());
        for (JsonNode roleNode : rolesNode) {
            rawRoles.add(roleNode.isTextual() ? roleNode.asText() : null);
        }
        return switch (RoleListParser.parse(rawRoles)) {
            case ParseRolesResult.Valid(var roles) -> roles;
            case ParseRolesResult.InvalidList(var reason) -> throw new IllegalArgumentException(
                    "Seed entry [" + index + "] invalid roles: " + reason);
            case ParseRolesResult.InvalidItems(var errors) -> throw new IllegalArgumentException(
                    "Seed entry [" + index + "] invalid roles: " + errors);
        };
    }

    private static String requiredText(JsonNode node, String field, int index) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException(
                    "Seed entry [" + index + "] field '" + field + "' must be a string");
        }
        return value.asText();
    }

    private static <T> T requireValid(ParseResult<T> result, String field, int index) {
        return switch (result) {
            case ParseResult.Valid<T> valid -> valid.value();
            case ParseResult.Invalid<T> invalid -> throw new IllegalArgumentException(
                    "Seed entry [" + index + "] invalid '" + field + "': " + invalid.reason());
        };
    }

    private InputStream open() throws IOException {
        if (location.startsWith("classpath:")) {
            String resource = location.substring("classpath:".length());
            InputStream in = JsonUserSeedSource.class.getClassLoader().getResourceAsStream(resource);
            if (in == null) {
                throw new IOException("Seed resource not found in classpath: " + resource);
            }
            return in;
        }
        return Files.newInputStream(Path.of(location));
    }
}
