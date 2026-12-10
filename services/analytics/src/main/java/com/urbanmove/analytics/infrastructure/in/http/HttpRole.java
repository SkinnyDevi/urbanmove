package com.urbanmove.analytics.infrastructure.in.http;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.access.Role;
import io.javalin.security.RouteRole;

/** Roles HTTP de autorización para los endpoints de analytics en `beforeMatched`. */
enum HttpRole implements RouteRole {
    MAINTENANCE_OR_ADMIN {
        @Override
        boolean allows(Caller caller) {
            return caller.hasRole(Role.MAINTENANCE) || caller.hasRole(Role.ADMIN);
        }
    },
    ADMIN {
        @Override
        boolean allows(Caller caller) {
            return caller.hasRole(Role.ADMIN);
        }
    };

    abstract boolean allows(Caller caller);
}
