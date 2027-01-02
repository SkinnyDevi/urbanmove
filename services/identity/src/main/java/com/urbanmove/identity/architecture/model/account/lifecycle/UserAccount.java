package com.urbanmove.identity.architecture.model.account.lifecycle;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import java.time.Instant;

/** Agregado de cuenta de usuario modelado como jerarquía sellada de estados (`ACTIVE -> DELETED`). */
public sealed interface UserAccount permits ActiveAccount, DeletedAccount {

    UserId userId();

    RoleSet roles();

    long version();

    Instant createdAt();

    Instant updatedAt();

    TransitionResult<ActiveAccount, Action> replaceRoles(RoleSet newRoles, Instant now);

    TransitionResult<DeletedAccount, Action> delete(Instant now);

    /** Acción de transición sobre la máquina de estados de la cuenta. */
    enum Action {
        UPDATE_ROLES,
        DELETE_ACCOUNT
    }
}
