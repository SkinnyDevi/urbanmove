package com.urbanmove.identity.infrastructure.in.http.answer;

import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import java.util.List;

/** Representación JSON del esquema `UserAccountPage` de `identity.yaml`. */
public record UserAccountPageResponse(List<UserAccountResponse> items, String nextCursor) {

    public static UserAccountPageResponse from(ListUsers.Page page) {
        return new UserAccountPageResponse(
                page.items().stream().map(UserAccountResponse::from).toList(),
                page.nextCursor().orElse(null));
    }
}
