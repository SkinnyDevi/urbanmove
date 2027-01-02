package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;

/** Puerto de entrada para reemplazar el conjunto de roles de una cuenta activa. */
public interface UpdateUserRoles {

    Result execute(Command command);

    record Command(Caller caller, UserId userId, RoleSet roles) {}

    /** Resultado sellado de la actualización de roles. */
    sealed interface Result {

        record Updated(ActiveAccount account) implements Result {}

        record NotFound() implements Result {}

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {}

        /** La cuenta está en un estado que rechaza la actualización de roles. */
        record InvalidState(UserAccount current, UserAccount.Action action, String reason) implements Result {}

        record ConcurrentUpdate() implements Result {}

        /** Siempre debe quedar un administrador humano activo. */
        record LastAdminCannotBeRemoved() implements Result {}
    }
}
