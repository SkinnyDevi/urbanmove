package com.urbanmove.profiles.architecture.ports.in.profile;

import com.urbanmove.profiles.architecture.model.access.Caller;

/** Puerto de entrada: dar de baja lógica de forma idempotente el perfil del usuario autenticado. */
public interface DeleteMyProfile {

    Result execute(Command command);

    /** Comando de baja lógica del perfil propio. */
    record Command(Caller caller) {
    }

    /** Resultado cerrado de la baja lógica del perfil propio. */
    sealed interface Result
            permits Result.Deleted,
                    Result.AlreadyDeleted,
                    Result.TombstoneCreated,
                    Result.Forbidden {

        /** El perfil activo pasó a estado DELETED borrando sus datos personales. */
        record Deleted() implements Result {
        }

        /** El perfil ya estaba en estado DELETED sin modificar deletedAt. */
        record AlreadyDeleted() implements Result {
        }

        /** Se creó una lápida DELETED antes de recibir UserRegistered. */
        record TombstoneCreated() implements Result {
        }

        /** El invocador no es un usuario humano con rol user. */
        record Forbidden() implements Result {
        }
    }
}
