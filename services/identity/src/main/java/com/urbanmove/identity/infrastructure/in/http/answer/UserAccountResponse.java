package com.urbanmove.identity.infrastructure.in.http.answer;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Representación JSON del esquema `UserAccount` de `identity.yaml`. */
public record UserAccountResponse(
        String userId,
        String email,
        List<String> roles,
        String status,
        String createdAt,
        String updatedAt,
        String deletedAt) {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    public static UserAccountResponse from(UserAccount account) {
        return switch (account) {
            case ActiveAccount active -> of(active, active.email().value(), null);
            case DeletedAccount deleted -> of(deleted, null, TIMESTAMP.format(deleted.deletedAt()));
        };
    }

    public static String statusOf(UserAccount account) {
        return switch (account) {
            case ActiveAccount _ -> "ACTIVE";
            case DeletedAccount _ -> "DELETED";
        };
    }

    private static UserAccountResponse of(UserAccount account, String email, String deletedAt) {
        return new UserAccountResponse(
                account.userId().value(),
                email,
                account.roles().toValues(),
                statusOf(account),
                TIMESTAMP.format(account.createdAt()),
                TIMESTAMP.format(account.updatedAt()),
                deletedAt);
    }
}
