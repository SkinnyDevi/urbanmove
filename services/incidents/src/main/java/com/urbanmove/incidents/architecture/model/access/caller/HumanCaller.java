package com.urbanmove.incidents.architecture.model.access.caller;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.UserId;

/** Persona identificada por su `userId`. */
public record HumanCaller(UserId userId, RoleSet roles) implements Caller {

    @Override
    public boolean can(Permission permission) {
        return permission.isGrantedTo(roles);
    }

    public boolean canViewIncidentsOf(UserId reporterId) {
        return can(Permission.VIEW_ALL) || (can(Permission.VIEW_OWN) && userId.equals(reporterId));
    }
}
