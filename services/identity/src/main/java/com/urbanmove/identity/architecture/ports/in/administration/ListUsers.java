package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.model.account.UserPage;

/** Puerto de entrada para listar cuentas registradas con filtros y paginación. */
public interface ListUsers {

    Result execute(Query query);

    record Query(Caller caller, UserFilter filter, PageRequest page) {}

    /** Resultado sellado del listado administrativo de cuentas. */
    sealed interface Result {

        record Listed(UserPage page) implements Result {}

        record InvalidCursor() implements Result {}

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {}
    }
}
