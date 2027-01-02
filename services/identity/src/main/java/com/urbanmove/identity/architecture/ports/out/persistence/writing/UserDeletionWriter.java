package com.urbanmove.identity.architecture.ports.out.persistence.writing;

import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;

/** Puerto de salida para dar de baja una cuenta y liberar su correo. */
public interface UserDeletionWriter {

    DeleteAccountOutcome deleteAccount(
            DeletedAccount deletedAccount, EmailAddress releasedEmail, long expectedVersion);

    /** Resultado de ejecutar la baja lógica liberando el candado del correo. */
    sealed interface DeleteAccountOutcome {

        record Deleted() implements DeleteAccountOutcome {}

        record ConcurrentUpdate() implements DeleteAccountOutcome {}

        record NotFound() implements DeleteAccountOutcome {}

        record LastAdminConflict() implements DeleteAccountOutcome {}
    }
}
