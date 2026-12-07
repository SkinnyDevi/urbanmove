package com.urbanmove.identity.infrastructure.in.http;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import io.javalin.security.RouteRole;

/** Roles de acceso HTTP declarados en las rutas de Javalin (incluyendo restricción a cuentas humanas). */
enum HttpRole implements RouteRole {
    USER,
    MAINTENANCE,
    ADMIN,
    HUMAN_USER,
    HUMAN_ADMIN;

    boolean permits(Caller caller) {
        return switch (this) {
            case USER -> caller.hasRole(Role.USER);
            case MAINTENANCE -> caller.hasRole(Role.MAINTENANCE);
            case ADMIN -> caller.hasRole(Role.ADMIN);
            case HUMAN_USER -> caller.isHumanWithRole(Role.USER);
            case HUMAN_ADMIN -> caller.isHumanAdmin();
        };
    }
}
