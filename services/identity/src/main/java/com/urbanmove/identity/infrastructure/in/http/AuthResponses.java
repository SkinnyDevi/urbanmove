package com.urbanmove.identity.infrastructure.in.http;

import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** DTOs JSON y mappers exhaustivos (ADR-008 D3) conformes a `docs/contracts/openapi/identity.yaml`. */
public final class AuthResponses {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private AuthResponses() {
    }

    public static String statusOf(UserAccount account) {
        return switch (account) {
            case UserAccount.Active active -> "ACTIVE";
            case UserAccount.Deleted deleted -> "DELETED";
        };
    }

    public static UserAccountResponse fromAccount(UserAccount account) {
        return switch (account) {
            case UserAccount.Active active -> new UserAccountResponse(
                    active.userId().value(),
                    active.email().value(),
                    active.roles().toValues(),
                    "ACTIVE",
                    format(active.createdAt()),
                    format(active.updatedAt()),
                    null);
            case UserAccount.Deleted deleted -> new UserAccountResponse(
                    deleted.userId().value(),
                    null,
                    deleted.roles().toValues(),
                    "DELETED",
                    format(deleted.createdAt()),
                    format(deleted.updatedAt()),
                    format(deleted.deletedAt()));
        };
    }

    public static LoginResponse fromLogin(
            AuthenticateUser.AccessToken token, UserAccount.Active account) {
        return new LoginResponse(
                token.accessToken(),
                token.tokenType(),
                token.expiresInSeconds(),
                fromAccount(account));
    }

    public static UserAccountPageResponse fromPage(ListUsers.Page page) {
        List<UserAccountResponse> items = page.items().stream()
                .map(AuthResponses::fromAccount)
                .toList();
        return new UserAccountPageResponse(items, page.nextCursor().orElse(null));
    }

    private static String format(Instant instant) {
        return TIMESTAMP.format(instant);
    }

    /** Representación JSON del esquema `UserAccount`. */
    public record UserAccountResponse(
            String userId,
            String email,
            List<String> roles,
            String status,
            String createdAt,
            String updatedAt,
            String deletedAt) {
    }

    /** Representación JSON del esquema `LoginResponse` con el token redactado en `toString`. */
    public record LoginResponse(
            String accessToken,
            String tokenType,
            long expiresIn,
            UserAccountResponse user) {

        @Override
        public String toString() {
            return "LoginResponse[tokenType=" + tokenType
                    + ", expiresIn=" + expiresIn
                    + ", user=" + user
                    + ", accessToken=REDACTED]";
        }
    }

    /** Representación JSON del esquema `UserAccountPage`. */
    public record UserAccountPageResponse(List<UserAccountResponse> items, String nextCursor) {
    }
}
