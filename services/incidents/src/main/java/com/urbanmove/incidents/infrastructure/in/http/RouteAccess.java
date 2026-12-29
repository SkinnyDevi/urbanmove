package com.urbanmove.incidents.infrastructure.in.http;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.access.Permission;
import io.javalin.security.RouteRole;
import java.util.Set;

/** Quién puede usar una ruta. */
sealed interface RouteAccess extends RouteRole {

    static RouteAccess withAnyOf(Permission... permissions) {
        return new Permitted(Set.of(permissions));
    }

    /** Cualquiera, sin token. */
    record Open() implements RouteAccess {
    }

    /** Quien tenga al menos uno de los permisos. */
    record Permitted(Set<Permission> permissions) implements RouteAccess {

        boolean admits(Caller caller) {
            return permissions.stream().anyMatch(caller::can);
        }
    }
}
