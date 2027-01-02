package com.urbanmove.identity.infrastructure.out.persistence.item;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_ACTIVE;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.STATUS_DELETED;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.requiredInstant;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.requiredLong;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.requiredString;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Conversión bidireccional entre el agregado sellado UserAccount y los ítems de DynamoDB. */
public final class UserItems {

    private UserItems() {
    }

    public static Map<String, AttributeValue> toItem(UserAccount account) {
        Map<String, AttributeValue> item = commonAttributes(account);
        switch (account) {
            case ActiveAccount active -> putActiveAttributes(item, active);
            case DeletedAccount deleted -> putDeletedAttributes(item, deleted);
        }
        return item;
    }

    public static UserAccount fromItem(Map<String, AttributeValue> item) {
        String status = requiredString(item, "status");
        return switch (status) {
            case "ACTIVE" -> activeAccount(item);
            case "DELETED" -> deletedAccount(item);
            default -> throw new IllegalStateException("Unknown account status in DynamoDB: " + status);
        };
    }

    private static Map<String, AttributeValue> commonAttributes(UserAccount account) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(IdentityTable.userKey(account.userId().value())));
        item.put(GSI1_SK, s(IdentityTable.userSortKey(account.createdAt(), account.userId())));
        item.put("userId", s(account.userId().value()));
        item.put("roles", AttributeValue.fromL(
                account.roles().toValues().stream().map(AttributeValues::s).toList()));
        item.put("version", n(account.version()));
        item.put("createdAt", s(IdentityTable.timestamp(account.createdAt())));
        item.put("updatedAt", s(IdentityTable.timestamp(account.updatedAt())));
        return item;
    }

    private static void putActiveAttributes(Map<String, AttributeValue> item, ActiveAccount active) {
        item.put(GSI1_PK, s(STATUS_ACTIVE));
        item.put("status", s("ACTIVE"));
        item.put("email", s(active.email().value()));
        item.put("passwordHash", s(active.passwordHash().value()));
    }

    private static void putDeletedAttributes(Map<String, AttributeValue> item, DeletedAccount deleted) {
        item.put(GSI1_PK, s(STATUS_DELETED));
        item.put("status", s("DELETED"));
        item.put("deletedAt", s(IdentityTable.timestamp(deleted.deletedAt())));
    }

    private static ActiveAccount activeAccount(Map<String, AttributeValue> item) {
        return new ActiveAccount(
                new UserId(requiredString(item, "userId")),
                new EmailAddress(requiredString(item, "email")),
                new PasswordHash(requiredString(item, "passwordHash")),
                roles(item),
                requiredLong(item, "version"),
                requiredInstant(item, "createdAt"),
                requiredInstant(item, "updatedAt"));
    }

    private static DeletedAccount deletedAccount(Map<String, AttributeValue> item) {
        return new DeletedAccount(
                new UserId(requiredString(item, "userId")),
                roles(item),
                requiredLong(item, "version"),
                requiredInstant(item, "createdAt"),
                requiredInstant(item, "updatedAt"),
                requiredInstant(item, "deletedAt"));
    }

    private static RoleSet roles(Map<String, AttributeValue> item) {
        AttributeValue stored = Objects.requireNonNull(item.get("roles"), "Missing roles attribute");
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (AttributeValue role : stored.l()) {
            roles.add(Role.fromValue(role.s()));
        }
        return new RoleSet(roles);
    }
}
