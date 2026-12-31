package com.urbanmove.incidents.infrastructure.in.http.access;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import java.util.Set;

/** Quien tenga al menos uno de los permisos. */
public record PermittedRoute(Set<Permission> permissions) implements RouteAccess {

    public boolean admits(Caller caller) {
        return permissions.stream().anyMatch(caller::can);
    }
}
