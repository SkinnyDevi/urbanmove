package com.urbanmove.identity.architecture.ports.out.persistence;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.Lookup;

import java.util.List;
import java.util.Optional;

/** Puerto de salida para consultar cuentas de usuario sin efectos secundarios. */
public interface UserReader {

    Lookup<UserAccount> findById(UserId userId);

    Lookup<UserAccount> findByEmail(EmailAddress email);

    ListOutcome list(SearchQuery query);

    /** Filtro de estado de cuenta para listados administrativos. */
    enum StateFilter {
        ACTIVE,
        DELETED
    }

    /** Criterios opcionales de filtrado y paginación para listar cuentas. */
    record SearchQuery(
            Optional<Role> role,
            Optional<StateFilter> state,
            int limit,
            Optional<String> cursor) {
    }

    /** Página inmutable de cuentas devuelta por el listado con cursor opcional. */
    record UserPage(List<UserAccount> items, Optional<String> nextCursor) {

        public UserPage {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado del listado paginado con detección tipada de cursor inválido. */
    sealed interface ListOutcome permits ListOutcome.Listed, ListOutcome.InvalidCursor {

        /** Página de cuentas que cumplen los criterios de búsqueda. */
        record Listed(UserPage page) implements ListOutcome {
        }

        /** El cursor recibido no corresponde a un cursor válido del repositorio. */
        record InvalidCursor() implements ListOutcome {
        }
    }
}
