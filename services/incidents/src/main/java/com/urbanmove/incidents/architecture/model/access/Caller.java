package com.urbanmove.incidents.architecture.model.access;

/** Quién llama: una persona o un servicio técnico, que nunca tiene permisos sobre incidencias. */
public sealed interface Caller {

    RoleSet roles();

    boolean can(Permission permission);

    /** Persona identificada por su `userId`. */
    record Human(UserId userId, RoleSet roles) implements Caller {

        @Override
        public boolean can(Permission permission) {
            return permission.isGrantedTo(roles);
        }

        public boolean canViewIncidentsOf(UserId reporterId) {
            return can(Permission.VIEW_ALL) || (can(Permission.VIEW_OWN) && userId.equals(reporterId));
        }
    }

    /** Servicio identificado por su `serviceId`. */
    record Service(ServiceId serviceId, RoleSet roles) implements Caller {

        @Override
        public boolean can(Permission permission) {
            return false;
        }
    }
}
