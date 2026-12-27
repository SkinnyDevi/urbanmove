package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.access.Caller;

/** Puerto de entrada para dar de baja lógica la cuenta del usuario autenticado. */
public interface DeleteCurrentUser {

    Result execute(Command command);

    /** Comando de baja propia con la identidad del invocador. */
    record Command(Caller caller) {
    }

    /** Resultado sellado de la baja lógica idempotente de cuenta. */
    sealed interface Result
            permits Result.Deleted,
                    Result.AlreadyDeleted,
                    Result.NotFound,
                    Result.Forbidden,
                    Result.LastAdminCannotBeDeleted {

        /** Cuenta dada de baja y candado de correo liberado. */
        record Deleted() implements Result {
        }

        /** La cuenta ya estaba dada de baja previamente (operación idempotente). */
        record AlreadyDeleted() implements Result {
        }

        /** No existe ninguna cuenta para el identificador del invocador. */
        record NotFound() implements Result {
        }

        /** El invocador no es un usuario humano con rol `user`. */
        record Forbidden() implements Result {
        }

        /** No se puede dar de baja el último administrador humano activo del sistema. */
        record LastAdminCannotBeDeleted() implements Result {
        }
    }
}
