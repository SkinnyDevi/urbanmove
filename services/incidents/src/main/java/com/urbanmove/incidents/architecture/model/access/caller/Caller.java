package com.urbanmove.incidents.architecture.model.access.caller;

import com.urbanmove.incidents.architecture.model.access.Permission;
import com.urbanmove.incidents.architecture.model.access.RoleSet;

/** Quién llama: una persona o un servicio técnico, que nunca tiene permisos sobre incidencias. */
public sealed interface Caller
        permits HumanCaller, ServiceCaller {

    RoleSet roles();

    boolean can(Permission permission);
}
