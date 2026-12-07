package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;

/** Puerto de entrada para reemplazar el conjunto de roles de una cuenta activa. */
public interface UpdateUserRoles {

    Result execute(Command command);

    /** Comando administrativo de reemplazo completo de roles. */
    record Command(Caller caller, UserId userId, RoleSet roles) {
    }

    /** Resultado sellado de la actualización de roles. */
    sealed interface Result
            permits Result.Updated,
                    Result.NotFound,
                    Result.Forbidden,
                    Result.InvalidState,
                    Result.ConcurrentUpdate,
                    Result.LastAdminCannotBeRemoved {

        /** Cuenta activa con los nuevos roles aplicados. */
        record Updated(UserAccount.Active account) implements Result {
        }

        /** No existe ninguna cuenta con el identificador solicitado. */
        record NotFound() implements Result {
        }

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {
        }

        /** La cuenta está en un estado que rechaza la actualización de roles. */
        record InvalidState(UserAccount current, UserAccount.Action action, String reason) implements Result {
        }

        /** Conflicto de bloqueo optimista por modificación concurrente de la cuenta. */
        record ConcurrentUpdate() implements Result {
        }

        /** No se puede retirar el rol `admin` del último administrador humano activo. */
        record LastAdminCannotBeRemoved() implements Result {
        }
    }
}
