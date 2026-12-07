package com.urbanmove.identity.infrastructure.in.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RequestParserTest {

    private final RequestParser parser = new RequestParser(
            new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));

    @Test
    void parseRegisterAccumulatesAllFieldAndHeaderErrorsTogether() {
        String body = """
                {
                  "email": "not-an-email",
                  "password": "short",
                  "fullName": "   ",
                  "extraField": true
                }
                """;

        ApiProblem problem = assertThrows(
                ApiProblem.class, () -> parser.parseRegister(body, "not-a-uuid"));

        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals("/problems/validation", problem.type());
        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("Idempotency-Key", "extraField", "email", "password", "fullName")),
                "Expected all fields in " + fields);
    }

    @Test
    void parseRegisterRejectsMissingIdempotencyKeyAndUnknownFields() {
        String body = """
                {
                  "email": "laura@example.com",
                  "password": "StrongPassword2026!",
                  "fullName": "Laura Santana",
                  "roles": ["admin"]
                }
                """;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseRegister(body, null));

        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("Idempotency-Key", "roles")), fields.toString());
    }

    @Test
    void parseRegisterAcceptsValidInput() {
        UUID key = UUID.randomUUID();
        String body = """
                {
                  "email": "  Laura@Example.com ",
                  "password": "StrongPassword2026!",
                  "fullName": " Laura Santana "
                }
                """;

        RequestParser.ParsedRegister parsed = parser.parseRegister(body, key.toString());

        assertEquals("laura@example.com", parsed.email().value());
        assertEquals("Laura Santana", parsed.fullName().value());
        assertEquals(key, parsed.idempotencyKey());
        assertTrue(!parsed.toString().contains("StrongPassword2026!"));
    }

    @Test
    void parseLoginRejectsUnknownFieldsAndMissingCredentials() {
        String body = """
                {
                  "email": "bad",
                  "password": "",
                  "unexpected": 123
                }
                """;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseLogin(body));

        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("email", "password", "unexpected")), fields.toString());
    }

    @Test
    void parseUpdateUserRolesReportsIndexedErrorsAndDuplicates() {
        String body = """
                {
                  "roles": ["user", "superadmin", "user"],
                  "extra": "nope"
                }
                """;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseUpdateUserRoles(body));

        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("extra", "roles[1]", "roles[2]")), fields.toString());
    }

    @Test
    void parseUpdateUserRolesReportsCollectionLevelErrorOnEmptyList() {
        ApiProblem problem = assertThrows(
                ApiProblem.class, () -> parser.parseUpdateUserRoles("{\"roles\": []}"));

        assertEquals(List.of("roles"), errorFields(problem));
    }

    @Test
    void parseUpdateUserRolesAcceptsValidRoles() {
        RoleSet roles = parser.parseUpdateUserRoles("{\"roles\": [\"user\", \"maintenance\"]}");
        assertEquals(RoleSet.of(Role.USER, Role.MAINTENANCE), roles);
    }

    @Test
    void parseListUsersQueryValidatesAllQueryParametersTogether() {
        ApiProblem problem = assertThrows(
                ApiProblem.class,
                () -> parser.parseListUsersQuery("superuser", "ARCHIVED", "500", "   "));

        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("role", "status", "limit", "cursor")), fields.toString());
    }

    @Test
    void parseListUsersQueryAppliesDefaultsAndParsesValidParams() {
        RequestParser.ParsedListUsersQuery defaults = parser.parseListUsersQuery(null, null, null, null);
        assertEquals(Optional.empty(), defaults.role());
        assertEquals(Optional.empty(), defaults.status());
        assertEquals(50, defaults.limit());
        assertEquals(Optional.empty(), defaults.cursor());

        RequestParser.ParsedListUsersQuery custom =
                parser.parseListUsersQuery("admin", "ACTIVE", "25", "abc");
        assertEquals(Optional.of(Role.ADMIN), custom.role());
        assertEquals(Optional.of(ListUsers.AccountStateFilter.ACTIVE), custom.status());
        assertEquals(25, custom.limit());
        assertEquals(Optional.of("abc"), custom.cursor());
    }

    @Test
    void parseUserIdRejectsMalformedId() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseUserId("USER-1"));
        assertEquals(List.of("userId"), errorFields(problem));
    }

    @Test
    void rejectsJsonWithTrailingTokens() {
        ApiProblem problem = assertThrows(
                ApiProblem.class,
                () -> parser.parseLogin("{\"email\":\"laura@example.com\",\"password\":\"StrongPassword2026!\"} trailing"));
        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals(List.of("body"), errorFields(problem));
    }

    @Test
    void rejectsDuplicateJsonKeys() {
        String duplicateBody = """
                {
                  "email": "first@example.com",
                  "email": "second@example.com",
                  "password": "StrongPassword2026!"
                }
                """;
        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseLogin(duplicateBody));
        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals(List.of("body"), errorFields(problem));
    }

    @Test
    void rejectsNonCanonicalUuidInIdempotencyKey() {
        String body = """
                {
                  "email": "laura@example.com",
                  "password": "StrongPassword2026!",
                  "fullName": "Laura Santana"
                }
                """;
        ApiProblem problem = assertThrows(ApiProblem.class, () -> parser.parseRegister(body, "1-2-3-4-5"));
        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals(List.of("Idempotency-Key"), errorFields(problem));
    }

    @SuppressWarnings("unchecked")
    private static List<String> errorFields(ApiProblem problem) {
        List<ApiProblem.FieldError> errors = (List<ApiProblem.FieldError>) problem.extensions().get("errors");
        return errors.stream().map(ApiProblem.FieldError::field).toList();
    }
}
