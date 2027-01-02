package com.urbanmove.identity.architecture.model.account;

import com.urbanmove.identity.architecture.model.access.Role;
import java.util.Optional;

/** Filtros del listado de cuentas; un criterio vacío no filtra. */
public record UserFilter(Optional<Role> role, Optional<State> state) {

    /** Estado por el que se puede filtrar. */
    public enum State {
        ACTIVE,
        DELETED
    }
}
