package com.urbanmove.identity.architecture.ports.in.account;

import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import java.util.UUID;

/** Puerto de entrada para registrar una nueva cuenta de usuario. */
public interface RegisterUser {

    Result execute(Command command);

    record Command(
            EmailAddress email, NewPassword password, FullName fullName, UUID idempotencyKey, UUID correlationId) {}

    /** Resultado sellado del alta de una cuenta. */
    sealed interface Result {

        record Created(ActiveAccount account) implements Result {}

        /** Repetición de un alta ya completada con la misma clave; la cuenta puede haberse dado de baja después. */
        record Replayed(UserAccount account) implements Result {}

        record EmailAlreadyRegistered() implements Result {}

        /** La clave se usó antes en una petición distinta. */
        record IdempotencyKeyReused() implements Result {}
    }
}
