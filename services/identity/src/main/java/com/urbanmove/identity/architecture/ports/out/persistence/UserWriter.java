package com.urbanmove.identity.architecture.ports.out.persistence;

import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;

import java.util.List;
import java.util.UUID;

/** Puerto de salida para persistir mutaciones atómicas sobre cuentas de usuario. */
public interface UserWriter {

    CreateRegistrationOutcome createWithRegistration(
            UserAccount.Active account,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events);

    CreateSeededOutcome createSeeded(
            UserAccount.Active account,
            List<EventDispatcher.OutgoingEvent> events);

    UpdateRolesOutcome updateRoles(
            UserAccount.Active updatedAccount, RoleSet previousRoles, long expectedVersion);

    DeleteAccountOutcome deleteAccount(
            UserAccount.Deleted deletedAccount,
            EmailAddress releasedEmail,
            long expectedVersion);

    /** Resultado de persistir un alta de usuario con idempotencia y outbox. */
    sealed interface CreateRegistrationOutcome
            permits CreateRegistrationOutcome.Created,
                    CreateRegistrationOutcome.IdempotencyKeyConflict,
                    CreateRegistrationOutcome.EmailConflict {

        /** Cuenta, candado de correo, clave de idempotencia y outbox creados atómicamente. */
        record Created() implements CreateRegistrationOutcome {
        }

        /** La clave de idempotencia ya existía al ejecutar la transacción. */
        record IdempotencyKeyConflict() implements CreateRegistrationOutcome {
        }

        /** Ya existe otra cuenta activa con el mismo correo electrónico. */
        record EmailConflict() implements CreateRegistrationOutcome {
        }
    }

    /** Resultado de persistir una cuenta sembrada de forma idempotente. */
    sealed interface CreateSeededOutcome
            permits CreateSeededOutcome.Created, CreateSeededOutcome.AlreadyExists {

        /** Cuenta sembrada y evento registrados en la misma transacción. */
        record Created() implements CreateSeededOutcome {
        }

        /** La cuenta o su correo ya existían previamente. */
        record AlreadyExists() implements CreateSeededOutcome {
        }
    }

    /** Resultado de actualizar los roles con bloqueo optimista sobre la versión. */
    sealed interface UpdateRolesOutcome
            permits UpdateRolesOutcome.Updated,
                    UpdateRolesOutcome.ConcurrentUpdate,
                    UpdateRolesOutcome.NotFound,
                    UpdateRolesOutcome.LastAdminConflict {

        /** Roles actualizados correctamente incrementando la versión. */
        record Updated() implements UpdateRolesOutcome {
        }

        /** La versión almacenada difiere de la esperada por una escritura concurrente. */
        record ConcurrentUpdate() implements UpdateRolesOutcome {
        }

        /** La cuenta no existe en almacenamiento. */
        record NotFound() implements UpdateRolesOutcome {
        }

        /** No se puede retirar el rol `admin` del último administrador humano activo. */
        record LastAdminConflict() implements UpdateRolesOutcome {
        }
    }

    /** Resultado de ejecutar la baja lógica liberando el candado del correo. */
    sealed interface DeleteAccountOutcome
            permits DeleteAccountOutcome.Deleted,
                    DeleteAccountOutcome.ConcurrentUpdate,
                    DeleteAccountOutcome.NotFound,
                    DeleteAccountOutcome.LastAdminConflict {

        /** Baja lógica aplicada y candado del correo eliminado atómicamente. */
        record Deleted() implements DeleteAccountOutcome {
        }

        /** La versión almacenada difiere de la esperada por una escritura concurrente. */
        record ConcurrentUpdate() implements DeleteAccountOutcome {
        }

        /** La cuenta no existe en almacenamiento. */
        record NotFound() implements DeleteAccountOutcome {
        }

        /** No se puede dar de baja la última cuenta humana administradora activa. */
        record LastAdminConflict() implements DeleteAccountOutcome {
        }
    }
}
