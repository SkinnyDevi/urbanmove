package com.urbanmove.identity.infrastructure.in.http.answer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;
import java.time.Instant;
import org.junit.jupiter.api.Test;

final class LoginResponseTest {

    @Test
    void hidesTheTokenInToStringButNotInJson() throws JsonProcessingException {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.payload.signature";
        Instant now = Instant.parse("2026-11-15T08:55:00Z");
        ActiveAccount account = new ActiveAccount(
                new UserId("usr-0001"),
                new EmailAddress("laura@example.com"),
                new PasswordHash("pbkdf2_sha512$210000$salt$hash"),
                RoleSet.of(Role.USER),
                1L,
                now,
                now);

        LoginResponse response = LoginResponse.from(new AccessToken(jwt, "Bearer", 28800L), account);

        assertFalse(response.toString().contains(jwt));
        assertTrue(new ObjectMapper().writeValueAsString(response).contains(jwt));
    }
}
