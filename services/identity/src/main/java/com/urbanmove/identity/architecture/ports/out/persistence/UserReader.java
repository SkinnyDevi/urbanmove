package com.urbanmove.identity.architecture.ports.out.persistence;

import com.urbanmove.identity.architecture.model.account.PageRequest;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;

/** Puerto de salida para consultar cuentas de usuario sin efectos secundarios. */
public interface UserReader {

    Lookup<UserAccount> findById(UserId userId);

    Lookup<UserAccount> findByEmail(EmailAddress email);

    ListOutcome list(UserFilter filter, PageRequest page);

    /** Resultado sellado del listado paginado con detección tipada de cursor inválido. */
    sealed interface ListOutcome {

        record Listed(ListUsers.Page page) implements ListOutcome {}

        record InvalidCursor() implements ListOutcome {}
    }
}
