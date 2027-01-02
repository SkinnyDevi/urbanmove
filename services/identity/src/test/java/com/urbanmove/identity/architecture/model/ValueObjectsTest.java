package com.urbanmove.identity.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.ParseRolesResult;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleListParser;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.access.ServiceId;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;
import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Pruebas unitarias de los value objects, roles, invocadores y ocultación de secretos. */
@DisplayName("Value objects, roles y ocultación de secretos")
final class ValueObjectsTest {

    @Nested
    @DisplayName("Identificadores (UserId y ServiceId)")
    final class Identifiers {

        @Test
        @DisplayName("UserId valida el patrón ^usr-[a-z0-9-]+$")
        void userIdValidatesPattern() {
            var valid = assertInstanceOf(ParseResult.Valid.class, UserId.parse("usr-0007-abc"));
            assertEquals(new UserId("usr-0007-abc"), valid.value());

            assertInstanceOf(ParseResult.Invalid.class, UserId.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, UserId.parse(""));
            assertInstanceOf(ParseResult.Invalid.class, UserId.parse("usr-"));
            assertInstanceOf(ParseResult.Invalid.class, UserId.parse("svc-0007"));
            assertInstanceOf(ParseResult.Invalid.class, UserId.parse("usr-UPPER"));
            assertThrows(IllegalArgumentException.class, () -> new UserId("invalid-id"));
        }

        @Test
        @DisplayName("ServiceId valida el patrón ^svc-[a-z0-9-]+$")
        void serviceIdValidatesPattern() {
            var valid = assertInstanceOf(ParseResult.Valid.class, ServiceId.parse("svc-reservation-expiration"));
            assertEquals(new ServiceId("svc-reservation-expiration"), valid.value());

            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse(""));
            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse("svc-"));
            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse("usr-0007"));
            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse("svc-Upper"));
            assertThrows(IllegalArgumentException.class, () -> new ServiceId("usr-0001"));
        }
    }

    @Nested
    @DisplayName("EmailAddress y FullName")
    final class EmailAndFullName {

        @Test
        @DisplayName("EmailAddress recorta, pasa a minúsculas y valida formato y longitud")
        void emailNormalizesAndValidates() {
            var valid = assertInstanceOf(
                    ParseResult.Valid.class, EmailAddress.parse("  Laura.Santana+dev@Example.COM  "));
            assertEquals("laura.santana+dev@example.com", ((EmailAddress) valid.value()).value());
            assertEquals(
                    new EmailAddress("laura@example.com"),
                    new EmailAddress("  LAURA@EXAMPLE.COM "));

            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse("   "));
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse("missing-at.example.com"));
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse("user@localhost"));
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(".leading@example.com"));
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse("double..dot@example.com"));

            String atMax = "a".repeat(60) + "@" + "b".repeat(60) + "." + "c".repeat(60)
                    + "." + "d".repeat(60) + ".123456.com";
            assertEquals(EmailAddress.MAX_LENGTH, atMax.length());
            assertInstanceOf(ParseResult.Valid.class, EmailAddress.parse(atMax));

            String overMax = "a".repeat(63) + "@" + "b".repeat(63) + "." + "c".repeat(63)
                    + "." + "d".repeat(63) + ".com";
            assertTrue(overMax.length() > EmailAddress.MAX_LENGTH);
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(overMax));
            assertThrows(IllegalArgumentException.class, () -> new EmailAddress("not-an-email"));
        }

        @Test
        @DisplayName("FullName recorta espacios y exige entre 1 y 120 caracteres")
        void fullNameTrimsAndValidatesBounds() {
            var valid = assertInstanceOf(ParseResult.Valid.class, FullName.parse("  Laura Santana  "));
            assertEquals("Laura Santana", ((FullName) valid.value()).value());
            assertEquals(120, new FullName("A".repeat(120)).value().length());

            assertInstanceOf(ParseResult.Invalid.class, FullName.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, FullName.parse("   "));
            assertInstanceOf(ParseResult.Invalid.class, FullName.parse("A".repeat(121)));
            assertInstanceOf(ParseResult.Invalid.class, FullName.parse("  " + "A".repeat(120) + "  "));
            assertThrows(IllegalArgumentException.class, () -> new FullName("   "));
        }
    }

    @Nested
    @DisplayName("Contraseñas y ocultación de secretos en toString")
    final class PasswordsAndRedaction {

        @Test
        @DisplayName("RawPassword acepta 1..128 sin recortar; NewPassword exige 8..128 sin recortar")
        void distinguishesRawPasswordAndNewPasswordPolicies() {
            assertEquals(" ", new RawPassword(" ").value());
            assertEquals("short", new RawPassword("short").value());
            assertEquals(128, new RawPassword("x".repeat(128)).value().length());
            assertInstanceOf(ParseResult.Invalid.class, RawPassword.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, RawPassword.parse(""));
            assertInstanceOf(ParseResult.Invalid.class, RawPassword.parse("x".repeat(129)));

            assertInstanceOf(ParseResult.Invalid.class, NewPassword.parse("1234567"));
            // 4 emojis = 4 puntos de código Unicode aunque ocupen 8 chars UTF-16: debe rechazarse (< 8)
            assertInstanceOf(ParseResult.Invalid.class, NewPassword.parse("😀😀😀😀"));
            assertEquals("😀".repeat(8), new NewPassword("😀".repeat(8)).value());
            assertEquals(" 123456 ", new NewPassword(" 123456 ").value());
            assertEquals(128, new NewPassword("x".repeat(128)).value().length());
            assertInstanceOf(ParseResult.Invalid.class, NewPassword.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, NewPassword.parse("x".repeat(129)));
            assertThrows(IllegalArgumentException.class, () -> new NewPassword("short"));
        }

        @Test
        @DisplayName("PasswordHash rechaza nulos o en blanco")
        void passwordHashRejectsBlank() {
            assertInstanceOf(ParseResult.Valid.class, PasswordHash.parse("pbkdf2:210000:salt:hash"));
            assertInstanceOf(ParseResult.Invalid.class, PasswordHash.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, PasswordHash.parse("   "));
            assertThrows(IllegalArgumentException.class, () -> new PasswordHash(""));
        }

        @Test
        @DisplayName("toString nunca expone contraseñas, hashes ni tokens")
        void redactsSecretsInToString() {
            String rawSecret = "UltraSecretPassword123!";
            String hashSecret = "pbkdf2:210000:realSalt:realDigest";
            String jwtSecret = "eyJhbGciOiJIUzI1NiJ9.payload.signature";

            RawPassword rawPassword = new RawPassword(rawSecret);
            NewPassword newPassword = new NewPassword(rawSecret);
            PasswordHash passwordHash = new PasswordHash(hashSecret);
            AccessToken accessToken = new AccessToken(jwtSecret, "Bearer", 28800L);
            RegisterUser.Command registerCommand = new RegisterUser.Command(
                    new EmailAddress("laura@example.com"),
                    newPassword,
                    new FullName("Laura Santana"),
                    UUID.randomUUID(),
                    UUID.randomUUID());
            AuthenticateUser.Command authCommand = new AuthenticateUser.Command(
                    new EmailAddress("laura@example.com"), rawPassword);
            SeedUsers.Command seedCommand = new SeedUsers.Command(newPassword, UUID.randomUUID());

            assertFalse(rawPassword.toString().contains(rawSecret));
            assertFalse(newPassword.toString().contains(rawSecret));
            assertFalse(passwordHash.toString().contains(hashSecret));
            assertFalse(accessToken.toString().contains(jwtSecret));
            assertFalse(registerCommand.toString().contains(rawSecret));
            assertFalse(authCommand.toString().contains(rawSecret));
            assertFalse(seedCommand.toString().contains(rawSecret));
        }
    }

    @Nested
    @DisplayName("Role, RoleSet y Caller")
    final class RolesAndCaller {

        @Test
        @DisplayName("Role analiza los tres roles oficiales con coincidencia exacta")
        void roleParsesOfficialValues() {
            assertEquals(Role.USER, Role.fromValue("user"));
            assertEquals(Role.MAINTENANCE, Role.fromValue("maintenance"));
            assertEquals(Role.ADMIN, Role.fromValue("admin"));

            assertInstanceOf(ParseResult.Invalid.class, Role.parse(null));
            assertInstanceOf(ParseResult.Invalid.class, Role.parse("USER"));
            assertInstanceOf(ParseResult.Invalid.class, Role.parse("guest"));
            var unknownRole = assertThrows(IllegalArgumentException.class, () -> Role.fromValue("ADMIN"));
            assertEquals("Invalid role: must be one of: user, maintenance, admin", unknownRole.getMessage());
        }

        @Test
        @DisplayName("RoleSet calcula primaryRole y rechaza conjuntos vacíos o con nulos")
        void roleSetKeepsItsInvariants() {
            assertEquals(Role.USER, RoleSet.of(Role.USER).primaryRole());
            assertEquals(Role.MAINTENANCE, RoleSet.of(Role.USER, Role.MAINTENANCE).primaryRole());
            assertEquals(Role.ADMIN, RoleSet.of(Role.USER, Role.MAINTENANCE, Role.ADMIN).primaryRole());
            assertEquals(List.of("user", "admin"), RoleSet.of(Role.ADMIN, Role.USER).toValues());

            assertThrows(IllegalArgumentException.class, () -> new RoleSet(Set.of()));
            Set<Role> withNull = new HashSet<>();
            withNull.add(null);
            assertThrows(IllegalArgumentException.class, () -> new RoleSet(withNull));
        }

        @Test
        @DisplayName("RoleListParser distingue la lista ausente o vacía de los errores de sus elementos")
        void roleListParserReportsListAndItemErrors() {
            assertEquals(new ParseRolesResult.InvalidList("must be a non-empty list"), RoleListParser.parse(null));
            assertEquals(
                    new ParseRolesResult.InvalidList("must contain at least one role"),
                    RoleListParser.parse(List.of()));

            var mixedErrors = assertInstanceOf(
                    ParseRolesResult.InvalidItems.class,
                    RoleListParser.parse(Arrays.asList("user", "invalid-role", "user", null)));
            assertEquals(3, mixedErrors.errors().size());
            assertEquals(1, mixedErrors.errors().get(0).index());
            assertEquals(2, mixedErrors.errors().get(1).index());
            assertTrue(mixedErrors.errors().get(1).reason().contains("duplicate"));
            assertEquals(3, mixedErrors.errors().get(2).index());

            var valid = assertInstanceOf(
                    ParseRolesResult.Valid.class,
                    RoleListParser.parse(List.of("maintenance", "user")));
            assertEquals(RoleSet.of(Role.USER, Role.MAINTENANCE), valid.value());
        }

        @Test
        @DisplayName("Caller diferencia cuentas humanas de servicios técnicos y expone hasRole")
        void callerDistinguishesHumanAndService() {
            Caller human = new Caller.Human(new UserId("usr-0001"), RoleSet.of(Role.USER));
            Caller humanAdmin = new Caller.Human(new UserId("usr-0002"), RoleSet.of(Role.ADMIN));
            Caller service = new Caller.Service(new ServiceId("svc-incidents"), RoleSet.of(Role.ADMIN));

            assertTrue(human.hasRole(Role.USER));
            assertFalse(human.hasRole(Role.ADMIN));
            assertTrue(human.isHumanWithRole(Role.USER));
            assertFalse(human.isHumanAdmin());

            assertTrue(humanAdmin.isHumanAdmin());
            assertTrue(humanAdmin.isHumanWithRole(Role.ADMIN));

            assertTrue(service.hasRole(Role.ADMIN));
            assertFalse(service.hasRole(Role.USER));
            assertFalse(service.isHumanAdmin());
            assertFalse(service.isHumanWithRole(Role.ADMIN));
        }
    }
}
