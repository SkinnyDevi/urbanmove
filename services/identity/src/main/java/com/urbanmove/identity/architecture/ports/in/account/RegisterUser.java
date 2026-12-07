package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;

import java.util.UUID;

/** Puerto de entrada para registrar una nueva cuenta de usuario. */
public interface RegisterUser {

    Result execute(Command command);

    /** Comando de registro con la contraseña oculta en `toString`. */
    record Command(
            EmailAddress email,
            NewPassword password,
            FullName fullName,
            UUID idempotencyKey,
            UUID correlationId) {

        @Override
        public String toString() {
            return "Command[email=" + email
                    + ", password=REDACTED"
                    + ", fullName=" + fullName
                    + ", idempotencyKey=" + idempotencyKey
                    + ", correlationId=" + correlationId + "]";
        }
    }

    /** Resultado sellado del alta de una cuenta. */
    sealed interface Result
            permits Result.Created,
                    Result.Replayed,
                    Result.EmailAlreadyRegistered,
                    Result.IdempotencyKeyReused {

        /** Cuenta creada y evento `UserRegistered` despachado. */
        record Created(UserAccount.Active account) implements Result {
        }

        /** Repetición idempotente de un alta ya completado con la misma clave. */
        record Replayed(UserAccount account) implements Result {
        }

        /** Ya existe una cuenta activa asociada al correo proporcionado. */
        record EmailAlreadyRegistered() implements Result {
        }

        /** La clave de idempotencia se utilizó anteriormente en una petición distinta. */
        record IdempotencyKeyReused() implements Result {
        }
    }
}
