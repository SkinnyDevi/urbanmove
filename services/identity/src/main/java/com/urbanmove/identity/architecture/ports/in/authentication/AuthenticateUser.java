package com.urbanmove.identity.architecture.ports.in.authentication;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.RawPassword;

/** Puerto de entrada para autenticar credenciales y emitir un JWT de acceso. */
public interface AuthenticateUser {

    Result execute(Command command);

    record Command(EmailAddress email, RawPassword password) {}

    /** Resultado sellado de la autenticación sin revelar existencia de correo. */
    sealed interface Result {

        record Authenticated(AccessToken token, ActiveAccount account) implements Result {}

        /** Correo desconocido, contraseña errónea o cuenta borrada, sin distinguirlos. */
        record InvalidCredentials() implements Result {}
    }
}
