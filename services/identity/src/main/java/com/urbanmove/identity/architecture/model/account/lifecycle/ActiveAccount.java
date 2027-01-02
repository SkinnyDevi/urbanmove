package com.urbanmove.identity.architecture.model.account.lifecycle;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import java.time.Instant;
import java.util.List;

/** Cuenta operativa con credenciales activas y correo asociado. */
public record ActiveAccount(
        UserId userId,
        EmailAddress email,
        PasswordHash passwordHash,
        RoleSet roles,
        long version,
        Instant createdAt,
        Instant updatedAt)
        implements UserAccount {

    public ActiveAccount {
        if (version < 1L) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt must not be before createdAt");
        }
    }

    public static AccountChange register(
            UserId userId,
            EmailAddress email,
            PasswordHash passwordHash,
            FullName fullName,
            RoleSet roles,
            Instant now) {
        return new AccountChange(
                new ActiveAccount(userId, email, passwordHash, roles, 1L, now, now),
                List.of(new DomainEvent.UserRegistered(userId, email, fullName, roles.primaryRole(), now)));
    }

    @Override
    public TransitionResult.Transitioned<ActiveAccount, Action> replaceRoles(RoleSet newRoles, Instant now) {
        return new TransitionResult.Transitioned<>(
                new ActiveAccount(userId, email, passwordHash, newRoles, version + 1L, createdAt, now));
    }

    @Override
    public TransitionResult.Transitioned<DeletedAccount, Action> delete(Instant now) {
        return new TransitionResult.Transitioned<>(
                new DeletedAccount(userId, roles, version + 1L, createdAt, now, now));
    }
}
