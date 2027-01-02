package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;

/** Puerto de entrada para consultar la cuenta del usuario autenticado. */
public interface GetCurrentUser {

    Result execute(Query query);

    record Query(Caller caller) {}

    /** Resultado sellado de consultar la cuenta propia. */
    sealed interface Result {

        record Found(ActiveAccount account) implements Result {}

        record AccountDeleted() implements Result {}

        /** El token es de un servicio técnico, que no tiene cuenta. */
        record NotAUserAccount() implements Result {}

        record NotFound() implements Result {}
    }
}
