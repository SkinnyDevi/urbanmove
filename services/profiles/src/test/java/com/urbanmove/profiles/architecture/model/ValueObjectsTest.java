package com.urbanmove.profiles.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.access.RoleSet;
import com.urbanmove.profiles.architecture.model.access.ServiceId;
import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests unitarios de todos los value objects de perfil y acceso. */
@DisplayName("Value objects del modelo de perfiles y acceso")
final class ValueObjectsTest {

    @Test
    @DisplayName("UserId valida el patrón ^usr-[a-z0-9-]+$ por igual en constructor y parse")
    void userIdValidatesConsistentRules() {
        var valid = assertInstanceOf(ParseResult.Valid.class, UserId.parse("usr-0007-a"));
        assertEquals(new UserId("usr-0007-a"), valid.value());

        for (String bad : Arrays.asList(null, "", "usr-", "svc-0007", "USR-0007", "usr_0007")) {
            assertInstanceOf(ParseResult.Invalid.class, UserId.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new UserId(bad));
        }
    }

    @Test
    @DisplayName("ServiceId valida el patrón ^svc-[a-z0-9-]+$ por igual en constructor y parse")
    void serviceIdValidatesConsistentRules() {
        var valid = assertInstanceOf(ParseResult.Valid.class, ServiceId.parse("svc-relocation-1"));
        assertEquals(new ServiceId("svc-relocation-1"), valid.value());

        for (String bad : Arrays.asList(null, "", "svc-", "usr-0007", "SVC-relay", "svc_1")) {
            assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new ServiceId(bad));
        }
    }

    @Test
    @DisplayName("EmailAddress normaliza, valida parte local (64 chars y puntos) y límite de 254 caracteres")
    void emailAddressNormalizesAndValidates() {
        var parsed = assertInstanceOf(
                ParseResult.Valid.class, EmailAddress.parse("  Laura.Santana+1@Example.COM  "));
        assertEquals(new EmailAddress("laura.santana+1@example.com"), parsed.value());
        assertEquals("laura@example.com", new EmailAddress("  LAURA@EXAMPLE.COM ").value());

        String exact64Local = "a".repeat(64) + "@example.com";
        assertInstanceOf(ParseResult.Valid.class, EmailAddress.parse(exact64Local));

        String over64Local = "a".repeat(65) + "@example.com";
        assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(over64Local));
        assertThrows(IllegalArgumentException.class, () -> new EmailAddress(over64Local));

        String exact254 = "a".repeat(64) + "@" + "b".repeat(61) + "." + "c".repeat(61) + "."
                + "d".repeat(61) + ".com";
        assertEquals(254, exact254.length());
        assertInstanceOf(ParseResult.Valid.class, EmailAddress.parse(exact254));

        String over254 = "a".repeat(64) + "@" + "b".repeat(61) + "." + "c".repeat(61) + "."
                + "d".repeat(62) + ".com";
        assertEquals(255, over254.length());
        assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(over254));
        assertThrows(IllegalArgumentException.class, () -> new EmailAddress(over254));

        for (String bad : Arrays.asList(
                null,
                "",
                "   ",
                "not-an-email",
                "a@b",
                "a@.com",
                "a b@c.com",
                ".laura@example.com",
                "laura.@example.com",
                "lau..ra@example.com")) {
            assertInstanceOf(ParseResult.Invalid.class, EmailAddress.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new EmailAddress(bad));
        }
    }

    @Test
    @DisplayName("FullName recorta espacios y exige entre 1 y 120 puntos de código Unicode antes del recorte")
    void fullNameTrimsAndValidatesBounds() {
        var parsed = assertInstanceOf(ParseResult.Valid.class, FullName.parse("  Laura Santana  "));
        assertEquals("Laura Santana", ((FullName) parsed.value()).value());
        assertEquals("Laura Santana", new FullName("  Laura Santana  ").value());

        String max120 = "A".repeat(120);
        assertEquals(max120, new FullName(max120).value());
        assertInstanceOf(ParseResult.Valid.class, FullName.parse(" " + "A".repeat(118) + " "));

        // 120 puntos de código Unicode (240 chars UTF-16) son válidos; 121 son inválidos.
        String emoji120 = "😀".repeat(120);
        assertEquals(240, emoji120.length());
        assertEquals(120, emoji120.codePointCount(0, emoji120.length()));
        assertInstanceOf(ParseResult.Valid.class, FullName.parse(emoji120));
        assertEquals(emoji120, new FullName(emoji120).value());

        String emoji121 = "😀".repeat(121);
        String paddedOver120 = " " + max120 + " ";
        String over120 = "A".repeat(121);
        for (String bad : Arrays.asList(null, "", "   ", "\t\n", over120, paddedOver120, emoji121)) {
            assertInstanceOf(ParseResult.Invalid.class, FullName.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new FullName(bad));
        }
    }

    @Test
    @DisplayName("PhoneNumber acepta el patrón del contrato y rechaza formatos inválidos o en blanco")
    void phoneNumberValidatesPattern() {
        for (String good : List.of("+34 612 345 678", "612345", "612-345-678", "+1-800-555-0199")) {
            var parsed = assertInstanceOf(ParseResult.Valid.class, PhoneNumber.parse(good));
            assertEquals(new PhoneNumber(good), parsed.value());
        }

        for (String bad : Arrays.asList(null, "", "      ", "12345", "+123456789012345678901", "abc12345")) {
            assertInstanceOf(ParseResult.Invalid.class, PhoneNumber.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new PhoneNumber(bad));
        }
    }

    @Test
    @DisplayName("VehicleType parsea BIKE y SCOOTER de forma estricta")
    void vehicleTypeParsesOfficialValuesOnly() {
        assertEquals(new ParseResult.Valid<>(VehicleType.BIKE), VehicleType.parse("BIKE"));
        assertEquals(new ParseResult.Valid<>(VehicleType.SCOOTER), VehicleType.parse("SCOOTER"));
        assertEquals(VehicleType.BIKE, VehicleType.fromValue("BIKE"));
        assertEquals(VehicleType.SCOOTER, VehicleType.fromValue("SCOOTER"));
        for (String bad : Arrays.asList(null, "", "bike", "CAR")) {
            assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> VehicleType.fromValue(bad));
        }
    }

    @Test
    @DisplayName("ZoneId valida slugs ^[a-z0-9-]+$ en constructor y parse")
    void zoneIdValidatesSlugPattern() {
        var parsed = assertInstanceOf(ParseResult.Valid.class, ZoneId.parse("las-canteras-1"));
        assertEquals(new ZoneId("las-canteras-1"), parsed.value());

        for (String bad : Arrays.asList(null, "", "Tafira", "tafira_1", "tafira centro")) {
            assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> new ZoneId(bad));
        }
    }

    @Test
    @DisplayName("Role expone value y parsea únicamente los tres roles oficiales")
    void roleParsesOfficialValues() {
        assertEquals("user", Role.USER.value());
        assertEquals("maintenance", Role.MAINTENANCE.value());
        assertEquals("admin", Role.ADMIN.value());

        assertEquals(new ParseResult.Valid<>(Role.USER), Role.parse("user"));
        assertEquals(new ParseResult.Valid<>(Role.MAINTENANCE), Role.parse("maintenance"));
        assertEquals(new ParseResult.Valid<>(Role.ADMIN), Role.parse("admin"));
        assertEquals(Role.ADMIN, Role.fromValue("admin"));
        for (String bad : Arrays.asList(null, "", "USER", "superadmin")) {
            assertInstanceOf(ParseResult.Invalid.class, Role.parse(bad));
            assertThrows(IllegalArgumentException.class, () -> Role.fromValue(bad));
        }
    }

    @Test
    @DisplayName("RoleSet es no vacío, rechaza duplicados con ItemError y expone contains y toValues")
    void roleSetEnforcesNonEmptyRejectsDuplicatesAndCollectsIndexedErrors() {
        var parsed = assertInstanceOf(
                RoleSet.ParseRolesResult.Valid.class,
                RoleSet.parse(List.of("user", "admin")));
        assertEquals(RoleSet.of(Role.USER, Role.ADMIN), parsed.value());
        assertTrue(parsed.value().contains(Role.USER));
        assertTrue(parsed.value().contains(Role.ADMIN));
        assertFalse(parsed.value().contains(Role.MAINTENANCE));
        assertFalse(parsed.value().contains(null));
        assertEquals(List.of("user", "admin"), parsed.value().toValues());

        var duplicateResult = assertInstanceOf(
                RoleSet.ParseRolesResult.Invalid.class,
                RoleSet.parse(List.of("user", "admin", "user")));
        assertEquals(
                List.of(new RoleSet.ItemError(2, "duplicate role: user")),
                duplicateResult.errors());

        var invalid = assertInstanceOf(
                RoleSet.ParseRolesResult.Invalid.class,
                RoleSet.parse(Arrays.asList("user", "ghost", "admin", null)));
        assertEquals(2, invalid.errors().size());
        assertEquals(1, invalid.errors().get(0).index());
        assertEquals(3, invalid.errors().get(1).index());

        var emptyResult = assertInstanceOf(
                RoleSet.ParseRolesResult.Invalid.class, RoleSet.parse(List.of()));
        assertEquals(1, emptyResult.errors().size());
        assertEquals(-1, emptyResult.errors().get(0).index());

        var nullResult = assertInstanceOf(
                RoleSet.ParseRolesResult.Invalid.class, RoleSet.parse(null));
        assertEquals(1, nullResult.errors().size());
        assertEquals(-1, nullResult.errors().get(0).index());

        assertThrows(IllegalArgumentException.class, () -> new RoleSet(Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new RoleSet(null));

        Set<Role> withNull = new HashSet<>();
        withNull.add(null);
        assertThrows(IllegalArgumentException.class, () -> new RoleSet(withNull));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("FullName rechaza nulos y cadenas vacías o de solo espacios")
    void fullNameRejectsBlankValues(String raw) {
        assertInstanceOf(ParseResult.Invalid.class, FullName.parse(raw));
        assertThrows(IllegalArgumentException.class, () -> new FullName(raw));
    }

    @Test
    @DisplayName("Caller distingue cuentas humanas de servicios internos y delega la comprobación de roles")
    void callerDistinguishesHumanAndService() {
        Caller human = new Caller.Human(new UserId("usr-1"), RoleSet.of(Role.USER, Role.ADMIN));
        Caller service = new Caller.Service(new ServiceId("svc-relay"), RoleSet.of(Role.ADMIN));

        assertInstanceOf(Caller.Human.class, human);
        assertInstanceOf(Caller.Service.class, service);
        assertTrue(human.hasRole(Role.USER));
        assertTrue(human.hasRole(Role.ADMIN));
        assertTrue(human.isHumanAdmin());
        assertTrue(human.isHumanWithRole(Role.USER));
        assertFalse(human.isHumanWithRole(Role.MAINTENANCE));
        assertFalse(human.hasRole(Role.MAINTENANCE));
        assertTrue(service.hasRole(Role.ADMIN));
        assertFalse(service.isHumanAdmin());
        assertFalse(service.isHumanWithRole(Role.ADMIN));
        assertFalse(service.hasRole(Role.USER));
    }
}
