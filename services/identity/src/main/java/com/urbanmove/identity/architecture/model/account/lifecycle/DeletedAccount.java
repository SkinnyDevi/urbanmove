package com.urbanmove.identity.architecture.model.account.lifecycle;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import java.time.Instant;

/** Cuenta dada de baja lógica, sin correo ni hash de contraseña. */
public record DeletedAccount(
        UserId userId, RoleSet roles, long version, Instant createdAt, Instant updatedAt, Instant deletedAt)
        implements UserAccount {

    public DeletedAccount {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt must not be before createdAt");
        }
        if (deletedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("deletedAt must not be before createdAt");
        }
    }

    @Override
    public TransitionResult<ActiveAccount, Action> replaceRoles(RoleSet newRoles, Instant now) {
        return new TransitionResult.Rejected<>(Action.UPDATE_ROLES, "Cannot update roles of a DELETED account.");
    }

    @Override
    public TransitionResult<DeletedAccount, Action> delete(Instant now) {
        return new TransitionResult.Rejected<>(Action.DELETE_ACCOUNT, "Account is already DELETED.");
    }
}
