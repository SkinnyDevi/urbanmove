package com.urbanmove.identity.architecture.ports.out.persistence.writing;

import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;

/** Puerto de salida para cambiar los roles de una cuenta activa. */
public interface UserRolesWriter {

    UpdateRolesOutcome updateRoles(ActiveAccount updatedAccount, RoleSet previousRoles, long expectedVersion);

    /** Resultado de actualizar los roles con bloqueo optimista sobre la versión. */
    sealed interface UpdateRolesOutcome {

        record Updated() implements UpdateRolesOutcome {}

        record ConcurrentUpdate() implements UpdateRolesOutcome {}

        record NotFound() implements UpdateRolesOutcome {}

        record LastAdminConflict() implements UpdateRolesOutcome {}
    }
}
