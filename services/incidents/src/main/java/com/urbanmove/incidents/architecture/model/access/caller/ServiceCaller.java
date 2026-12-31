package com.urbanmove.incidents.architecture.model.access.caller;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;

/** Servicio identificado por su `serviceId`. */
public record ServiceCaller(ServiceId serviceId, RoleSet roles) implements Caller {

    @Override
    public boolean can(Permission permission) {
        return false;
    }
}
