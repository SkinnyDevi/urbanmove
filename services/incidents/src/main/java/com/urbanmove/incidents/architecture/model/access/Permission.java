package com.urbanmove.incidents.architecture.model.access;

import java.util.Set;

/** Operación protegida sobre incidencias y roles humanos que la permiten. */
public enum Permission {
    REPORT(Role.USER),
    VIEW_OWN(Role.USER),
    VIEW_ALL(Role.MAINTENANCE, Role.ADMIN),
    HANDLE(Role.MAINTENANCE, Role.ADMIN),
    RETRY_RELAY(Role.ADMIN);

    private final Set<Role> roles;

    Permission(Role... roles) {
        this.roles = Set.of(roles);
    }

    public boolean isGrantedTo(RoleSet callerRoles) {
        return roles.stream().anyMatch(callerRoles::contains);
    }
}
