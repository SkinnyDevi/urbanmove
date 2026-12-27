package com.urbanmove.identity.architecture.ports.in.administration;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserAccount;

import java.util.List;
import java.util.Optional;

/** Puerto de entrada para listar cuentas registradas con filtros y paginación. */
public interface ListUsers {

    Result execute(Query query);

    /** Filtro opcional de estado de cuenta para listados administrativos. */
    enum AccountStateFilter {
        ACTIVE,
        DELETED
    }

    /** Consulta administrativa con el invocador y los criterios de filtrado y paginación. */
    record Query(
            Caller caller,
            Optional<Role> role,
            Optional<AccountStateFilter> status,
            int limit,
            Optional<String> cursor) {

        public Query {
            if (limit < 1 || limit > 200) {
                throw new IllegalArgumentException("limit must be between 1 and 200");
            }
        }
    }

    /** Página inmutable de cuentas devuelta por el listado con cursor opcional. */
    record Page(List<UserAccount> items, Optional<String> nextCursor) {

        public Page {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado del listado administrativo de cuentas. */
    sealed interface Result permits Result.Listed, Result.InvalidCursor, Result.Forbidden {

        /** Página de cuentas que cumplen los filtros solicitados. */
        record Listed(Page page) implements Result {
        }

        /** El cursor de paginación proporcionado no es válido. */
        record InvalidCursor() implements Result {
        }

        /** El invocador no es un administrador humano. */
        record Forbidden() implements Result {
        }
    }
}
