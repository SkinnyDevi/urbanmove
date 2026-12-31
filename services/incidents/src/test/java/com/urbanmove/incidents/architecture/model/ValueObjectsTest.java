package com.urbanmove.incidents.architecture.model;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.human;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.TransitionTable;
import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.HumanCaller;
import com.urbanmove.incidents.architecture.model.access.caller.ServiceCaller;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Formato de los identificadores, límites de textos, coordenadas y páginas, y permisos de quien llama. */
class ValueObjectsTest {

    private static final String EMOJI = "🚲";
    private static final TransitionTable PERMISSIONS = TransitionTable.parse("""
                         REPORT  VIEW_OWN  VIEW_ALL  HANDLE  RETRY_RELAY
            USER         yes     yes       no        no      no
            MAINTENANCE  no      no        yes       yes     no
            ADMIN        no      no        yes       yes     yes
            """);

    @ParameterizedTest(name = "{0}")
    @MethodSource("identifiers")
    void acceptsItsFormat(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        assertEquals(new Valid<>(constructor.apply(valid)), parser.apply(valid));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("identifiers")
    void rejectsEverythingElse(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        String withoutLastPart = valid.substring(0, valid.indexOf('-') + 1);
        Stream<String> invalid = Stream.of(
                null, "", valid.toUpperCase(), valid + "\n", " " + valid, valid + "_", "x" + withoutLastPart + "ñ");
        invalid.forEach(raw -> {
            assertThrows(IllegalArgumentException.class, () -> constructor.apply(raw));
            assertInstanceOf(Invalid.class, parser.apply(raw));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("prefixed")
    void requiresThePrefixAndSomethingAfterIt(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        String prefix = valid.substring(0, valid.indexOf('-') + 1);
        assertInstanceOf(Invalid.class, parser.apply(prefix));
        assertInstanceOf(Invalid.class, parser.apply("other-0001"));
        assertThrows(IllegalArgumentException.class, () -> constructor.apply(prefix));
    }

    private static Stream<Arguments> prefixed() {
        return Stream.of(
                identifier("usr-0007", UserId::new, UserId::parse),
                identifier("svc-incidents", ServiceId::new, ServiceId::parse),
                identifier("veh-0042", VehicleId::new, VehicleId::parse),
                identifier("inc-0089", IncidentId::new, IncidentId::parse),
                identifier("mnt-0012", MaintenanceOrderId::new, MaintenanceOrderId::parse));
    }

    private static Stream<Arguments> identifiers() {
        return Stream.concat(prefixed(), Stream.of(identifier("mesa-y-lopez", ZoneId::new, ZoneId::parse)));
    }

    private static Arguments identifier(
            String valid, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        return Arguments.of(valid, constructor, parser);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    void textsAreMeasuredInCodePoints(
            int limit, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        for (String valid : new String[] {" ", "x".repeat(limit), EMOJI.repeat(limit)}) {
            assertEquals(new Valid<>(constructor.apply(valid)), parser.apply(valid));
        }
        for (String invalid : new String[] {null, "", "x".repeat(limit + 1), EMOJI.repeat(limit + 1)}) {
            assertInstanceOf(Invalid.class, parser.apply(invalid));
            assertThrows(IllegalArgumentException.class, () -> constructor.apply(invalid));
        }
    }

    private static Stream<Arguments> texts() {
        return Stream.of(
                text(1000, IncidentDescription::new, IncidentDescription::parse),
                text(1000, Resolution::new, Resolution::parse),
                text(500, RejectionReason::new, RejectionReason::parse));
    }

    private static Arguments text(
            int limit, Function<String, Object> constructor, Function<String, ParseResult<?>> parser) {
        return Arguments.of(limit, constructor, parser);
    }

    @Test
    void relayErrorsAreCutAtFiveHundredCodePoints() {
        assertEquals("x".repeat(500), new RelayError("x".repeat(500)).text());
        assertEquals("x".repeat(500), new RelayError("x".repeat(501)).text());
        assertEquals(EMOJI.repeat(500), new RelayError(EMOJI.repeat(501)).text());
        assertThrows(IllegalArgumentException.class, () -> new RelayError(" "));
    }

    @ParameterizedTest
    @CsvSource({"90, 180", "-90, -180", "0, 0"})
    void coordinatesIncludeTheirLimits(double lat, double lon) {
        assertEquals(new Valid<>(new Location(lat, lon)), Location.parse(lat, lon));
    }

    @ParameterizedTest
    @CsvSource({"90.0001, 0", "-90.0001, 0", "0, 180.0001", "0, -180.0001", "NaN, 0", "0, NaN", "Infinity, 0"})
    void coordinatesOutsideTheirLimitsAreInvalid(double lat, double lon) {
        assertInstanceOf(Invalid.class, Location.parse(lat, lon));
        assertThrows(IllegalArgumentException.class, () -> new Location(lat, lon));
    }

    @Test
    void pagesHaveBetweenOneAndTwoHundredItems() {
        assertEquals(new Valid<>(new Limit(1)), Limit.parse(1));
        assertEquals(new Valid<>(new Limit(200)), Limit.parse(200));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 201})
    void otherPageSizesAreInvalid(int limit) {
        assertInstanceOf(Invalid.class, Limit.parse(limit));
        assertThrows(IllegalArgumentException.class, () -> new Limit(limit));
    }

    @Test
    void aRoleSetIsNeverEmpty() {
        assertThrows(IllegalArgumentException.class, () -> new RoleSet(Set.of()));
    }

    @Test
    void theTableCoversEveryRoleAndPermission() {
        assertEquals(Stream.of(Role.values()).map(Role::name).toList(), PERMISSIONS.states().stream().toList());
        assertEquals(Stream.of(Permission.values()).map(Permission::name).toList(), PERMISSIONS.operations());
    }

    @ParameterizedTest(name = "{0} {1}: {2}")
    @MethodSource("permissionCells")
    void eachRoleHasItsPermissions(Role role, Permission permission, String expected) {
        assertEquals(expected.equals("yes"), human("usr-0001", role).can(permission));
    }

    private static Stream<Arguments> permissionCells() {
        return PERMISSIONS.cells();
    }

    @ParameterizedTest
    @EnumSource
    void aServiceTokenHasNoPermissionEvenWithEveryRole(Permission permission) {
        RoleSet everyRole = RoleSet.of(Role.ADMIN, Role.MAINTENANCE, Role.USER);
        assertFalse(new ServiceCaller(new ServiceId("svc-incidents"), everyRole).can(permission));
    }

    @Test
    void severalRolesAddTheirPermissions() {
        HumanCaller userAndAdmin = new HumanCaller(USER.userId(), RoleSet.of(Role.USER, Role.ADMIN));
        assertTrue(userAndAdmin.can(Permission.REPORT));
        assertTrue(userAndAdmin.can(Permission.RETRY_RELAY));
    }

    @Test
    void usersOnlyViewTheirOwnIncidents() {
        assertTrue(USER.canViewIncidentsOf(USER.userId()));
        assertFalse(OTHER_USER.canViewIncidentsOf(USER.userId()));
        assertTrue(TECHNICIAN.canViewIncidentsOf(USER.userId()));
        assertTrue(ADMIN.canViewIncidentsOf(USER.userId()));
    }
}
