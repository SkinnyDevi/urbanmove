package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;

/** Puerto de entrada para consultar cualquier cuenta de usuario por su identificador. */
public interface GetUser {

    Result execute(Query query);

    record Query(Caller caller, UserId userId) {}

    /** Resultado sellado de la consulta administrativa individual. */
    sealed interface Result {

        /** Cuenta activa, o dada de baja para auditoría. */
        record Found(UserAccount account) implements Result {}

        record NotFound() implements Result {}

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {}
    }
}
