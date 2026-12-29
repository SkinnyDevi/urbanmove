package com.urbanmove.incidents.architecture.model.access;

import static com.urbanmove.incidents.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.USER;
import static com.urbanmove.incidents.IncidentSamples.human;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.TransitionTable;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Permisos de cada rol humano y de los tokens de servicio. */
class CallerTest {

    private static final TransitionTable TABLE = TransitionTable.parse("""
                         REPORT  VIEW_OWN  VIEW_ALL  HANDLE  RETRY_RELAY
            USER         yes     yes       no        no      no
            MAINTENANCE  no      no        yes       yes     no
            ADMIN        no      no        yes       yes     yes
            """);

    @Test
    void theTableCoversEveryRoleAndPermission() {
        assertEquals(Stream.of(Role.values()).map(Role::name).toList(), TABLE.states().stream().toList());
        assertEquals(Stream.of(Permission.values()).map(Permission::name).toList(), TABLE.operations());
    }

    @ParameterizedTest(name = "{0} {1}: {2}")
    @MethodSource("cells")
    void eachRoleHasItsPermissions(Role role, Permission permission, String expected) {
        assertEquals(expected.equals("yes"), human("usr-0001", role).can(permission));
    }

    private static Stream<Arguments> cells() {
        return TABLE.cells();
    }

    @ParameterizedTest
    @EnumSource
    void aServiceTokenHasNoPermissionEvenWithEveryRole(Permission permission) {
        RoleSet everyRole = RoleSet.of(Role.ADMIN, Role.MAINTENANCE, Role.USER);
        assertFalse(new Caller.Service(new ServiceId("svc-incidents"), everyRole).can(permission));
    }

    @Test
    void severalRolesAddTheirPermissions() {
        Caller.Human userAndAdmin = new Caller.Human(USER.userId(), RoleSet.of(Role.USER, Role.ADMIN));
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
