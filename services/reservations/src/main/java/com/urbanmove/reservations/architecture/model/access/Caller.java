package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.reservation.UserId;

/** Identidad del invocador autenticado: cuenta humana o servicio técnico. */
public sealed interface Caller permits Caller.Human, Caller.Service {

    RoleSet roles();

    default boolean hasRole(Role role) {
        return roles().contains(role);
    }

    default boolean isHumanAdmin() {
        return this instanceof Human human && human.hasRole(Role.ADMIN);
    }

    default boolean isHumanWithRole(Role role) {
        return this instanceof Human human && human.hasRole(role);
    }

    /** Invocador humano identificado por su `UserId`. */
    record Human(UserId userId, RoleSet roles) implements Caller {
    }

    /** Invocador técnico identificado por su `ServiceId`. */
    record Service(ServiceId serviceId, RoleSet roles) implements Caller {
    }
}
