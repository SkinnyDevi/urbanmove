package com.urbanmove.profiles.infrastructure.in.http;

import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import io.javalin.security.RouteRole;

/** Roles HTTP de las rutas de profiles que exigen invocador humano en beforeMatched. */
enum HttpRole implements RouteRole {
    HUMAN_USER {
        @Override
        boolean allows(Caller caller) {
            return caller.isHumanWithRole(Role.USER);
        }
    },
    HUMAN_ADMIN {
        @Override
        boolean allows(Caller caller) {
            return caller.isHumanAdmin();
        }
    };

    abstract boolean allows(Caller caller);
}
