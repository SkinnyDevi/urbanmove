package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.UserAccount;

/** Puerto de entrada para consultar la cuenta del usuario autenticado. */
public interface GetCurrentUser {

    Result execute(Query query);

    /** Consulta con la identidad del invocador autenticado. */
    record Query(Caller caller) {
    }

    /** Resultado sellado de consultar la cuenta propia. */
    sealed interface Result
            permits Result.Found, Result.AccountDeleted, Result.NotAUserAccount, Result.NotFound {

        /** Cuenta activa del usuario autenticado. */
        record Found(UserAccount.Active account) implements Result {
        }

        /** La cuenta asociada al token está dada de baja lógica. */
        record AccountDeleted() implements Result {
        }

        /** El invocador autenticado no corresponde a una cuenta humana. */
        record NotAUserAccount() implements Result {
        }

        /** No existe ninguna cuenta para el identificador del invocador. */
        record NotFound() implements Result {
        }
    }
}
