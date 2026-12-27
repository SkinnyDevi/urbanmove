package com.urbanmove.identity.architecture.model.account;

import com.urbanmove.identity.architecture.model.TransitionResult;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;

import java.time.Instant;
import java.util.List;

/** Agregado de cuenta de usuario modelado como jerarquía sellada de estados. */
public sealed interface UserAccount permits UserAccount.Active, UserAccount.Deleted {

    UserId userId();

    RoleSet roles();

    long version();

    Instant createdAt();

    Instant updatedAt();

    TransitionResult<Active, Action> replaceRoles(RoleSet newRoles, Instant now);

    TransitionResult<Deleted, Action> delete(Instant now);

    static Registered register(
            UserId userId,
            EmailAddress email,
            PasswordHash passwordHash,
            FullName fullName,
            RoleSet roles,
            Instant now) {
        Active account = new Active(userId, email, passwordHash, roles, 1L, now, now);
        DomainEvent registeredEvent = new DomainEvent.UserRegistered(
                userId, email, fullName, roles.primaryRole(), now);
        return new Registered(account, List.of(registeredEvent));
    }

    /** Acción de transición sobre la máquina de estados de la cuenta. */
    enum Action {
        UPDATE_ROLES,
        DELETE_ACCOUNT
    }

    /** Resultado de registrar una cuenta junto con los eventos de dominio generados. */
    record Registered(Active account, List<DomainEvent> events) {

        public Registered {
            events = List.copyOf(events);
        }
    }

    /** Cuenta operativa con credenciales activas y correo asociado. */
    record Active(
            UserId userId,
            EmailAddress email,
            PasswordHash passwordHash,
            RoleSet roles,
            long version,
            Instant createdAt,
            Instant updatedAt) implements UserAccount {

        public Active {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (updatedAt.isBefore(createdAt)) {
                throw new IllegalArgumentException("updatedAt must not be before createdAt");
            }
        }

        @Override
        public TransitionResult<Active, Action> replaceRoles(RoleSet newRoles, Instant now) {
            return new TransitionResult.Transitioned<>(
                    new Active(userId, email, passwordHash, newRoles, version + 1L, createdAt, now));
        }

        @Override
        public TransitionResult<Deleted, Action> delete(Instant now) {
            return new TransitionResult.Transitioned<>(
                    new Deleted(userId, roles, version + 1L, createdAt, now, now));
        }
    }

    /** Cuenta dada de baja lógica, sin correo ni hash de contraseña. */
    record Deleted(
            UserId userId,
            RoleSet roles,
            long version,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) implements UserAccount {

        public Deleted {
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
        public TransitionResult<Active, Action> replaceRoles(RoleSet newRoles, Instant now) {
            return new TransitionResult.Rejected<>(
                    Action.UPDATE_ROLES, "Cannot update roles of a DELETED account.");
        }

        @Override
        public TransitionResult<Deleted, Action> delete(Instant now) {
            return new TransitionResult.Rejected<>(
                    Action.DELETE_ACCOUNT, "Account is already DELETED.");
        }
    }
}
