package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.access.Caller;

/** Puerto de entrada para dar de baja lógica la cuenta del usuario autenticado. */
public interface DeleteCurrentUser {

    Result execute(Command command);

    record Command(Caller caller) {}

    /** Resultado sellado de la baja lógica idempotente de cuenta. */
    sealed interface Result {

        record Deleted() implements Result {}

        /** Ya estaba dada de baja: la operación es idempotente. */
        record AlreadyDeleted() implements Result {}

        record NotFound() implements Result {}

        /** El invocador no es un usuario humano con rol `user`. */
        record Forbidden() implements Result {}

        /** Siempre debe quedar un administrador humano activo. */
        record LastAdminCannotBeDeleted() implements Result {}
    }
}
