package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import java.util.List;
import java.util.Optional;

/** Puerto de entrada para listar cuentas registradas con filtros y paginación. */
public interface ListUsers {

    Result execute(Query query);

    record Query(Caller caller, UserFilter filter, PageRequest page) {}

    /** Página de cuentas, de la más antigua a la más reciente, con cursor si hay más. */
    record Page(List<UserAccount> items, Optional<String> nextCursor) {

        public Page {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado del listado administrativo de cuentas. */
    sealed interface Result {

        record Listed(Page page) implements Result {}

        record InvalidCursor() implements Result {}

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {}
    }
}
