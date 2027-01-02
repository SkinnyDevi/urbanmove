package com.urbanmove.identity.infrastructure.in.http.answer;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;

/** Representación JSON del esquema `LoginResponse` de `identity.yaml`, con el token oculto en `toString`. */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, UserAccountResponse user) {

    public static LoginResponse from(AccessToken token, ActiveAccount account) {
        return new LoginResponse(
                token.accessToken(),
                token.tokenType(),
                token.expiresInSeconds(),
                UserAccountResponse.from(account));
    }

    @Override
    public String toString() {
        return "LoginResponse[tokenType=" + tokenType
                + ", expiresIn=" + expiresIn
                + ", user=" + user
                + ", accessToken=REDACTED]";
    }
}
