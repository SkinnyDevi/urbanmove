package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;

/** Puerto de entrada para consultar cualquier cuenta de usuario por su identificador. */
public interface GetUser {

    Result execute(Query query);

    /** Consulta administrativa por identificador de usuario. */
    record Query(Caller caller, UserId userId) {
    }

    /** Resultado sellado de la consulta administrativa individual. */
    sealed interface Result permits Result.Found, Result.NotFound, Result.Forbidden {

        /** Cuenta encontrada (activa o dada de baja para auditoría). */
        record Found(UserAccount account) implements Result {
        }

        /** No existe ninguna cuenta con el identificador solicitado. */
        record NotFound() implements Result {
        }

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {
        }
    }
}
