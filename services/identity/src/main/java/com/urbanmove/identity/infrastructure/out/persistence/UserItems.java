package com.urbanmove.identity.infrastructure.out.persistence;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_ACTIVE;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_DELETED;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Conversión bidireccional entre el agregado sellado UserAccount y los ítems de DynamoDB. */
final class UserItems {

    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private UserItems() {
    }

    static String timestamp(Instant instant) {
        return TIMESTAMP_FORMATTER.format(instant);
    }

    static Map<String, AttributeValue> toItem(UserAccount account) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(IdentityTable.userKey(account.userId().value())));
        item.put(GSI1_SK, s(IdentityTable.userSortKey(account.createdAt(), account.userId())));
        item.put("userId", s(account.userId().value()));
        item.put("roles", AttributeValue.fromL(account.roles().toValues().stream().map(UserItems::s).toList()));
        item.put("version", n(account.version()));
        item.put("createdAt", s(timestamp(account.createdAt())));
        item.put("updatedAt", s(timestamp(account.updatedAt())));

        switch (account) {
            case UserAccount.Active active -> {
                item.put(GSI1_PK, s(STATUS_ACTIVE));
                item.put("status", s("ACTIVE"));
                item.put("email", s(active.email().value()));
                item.put("passwordHash", s(active.passwordHash().value()));
            }
            case UserAccount.Deleted deleted -> {
                item.put(GSI1_PK, s(STATUS_DELETED));
                item.put("status", s("DELETED"));
                item.put("deletedAt", s(timestamp(deleted.deletedAt())));
            }
        }
        return item;
    }

    static UserAccount fromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        UserId userId = new UserId(requiredString(item, "userId"));
        String status = requiredString(item, "status");
        RoleSet roles = readRoles(item);
        long version = Long.parseLong(requiredNumber(item, "version"));
        Instant createdAt = Instant.parse(requiredString(item, "createdAt"));
        Instant updatedAt = Instant.parse(requiredString(item, "updatedAt"));

        return switch (status) {
            case "ACTIVE" -> new UserAccount.Active(
                    userId,
                    new EmailAddress(requiredString(item, "email")),
                    new PasswordHash(requiredString(item, "passwordHash")),
                    roles,
                    version,
                    createdAt,
                    updatedAt);
            case "DELETED" -> new UserAccount.Deleted(
                    userId,
                    roles,
                    version,
                    createdAt,
                    updatedAt,
                    Instant.parse(requiredString(item, "deletedAt")));
            default -> throw new IllegalStateException("Unknown account status in DynamoDB: " + status);
        };
    }

    private static RoleSet readRoles(Map<String, AttributeValue> item) {
        AttributeValue rolesAttr = Objects.requireNonNull(item.get("roles"), "Missing roles attribute");
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (AttributeValue entry : rolesAttr.l()) {
            roles.add(Role.fromValue(entry.s()));
        }
        return new RoleSet(roles);
    }

    private static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + name + "' in DynamoDB item");
        }
        return value.s();
    }

    private static String requiredNumber(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) {
            throw new IllegalStateException("Missing number attribute '" + name + "' in DynamoDB item");
        }
        return value.n();
    }

    static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }
}
