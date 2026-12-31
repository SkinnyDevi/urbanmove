package com.urbanmove.incidents.infrastructure.in.http.access;

import com.urbanmove.incidents.architecture.model.access.Permission;
import io.javalin.security.RouteRole;
import java.util.Set;

/** Quién puede usar una ruta. */
public sealed interface RouteAccess extends RouteRole
        permits PublicRoute, PermittedRoute {

    static RouteAccess withAnyOf(Permission... permissions) {
        return new PermittedRoute(Set.of(permissions));
    }
}
