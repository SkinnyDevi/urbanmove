package com.urbanmove.identity.architecture.ports.in.authentication;

import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.RawPassword;

/** Puerto de entrada para autenticar credenciales y emitir un JWT de acceso. */
public interface AuthenticateUser {

    Result execute(Command command);

    /** Comando de inicio de sesión con la contraseña oculta en `toString`. */
    record Command(EmailAddress email, RawPassword password) {

        @Override
        public String toString() {
            return "Command[email=" + email + ", password=REDACTED]";
        }
    }

    /** Token de acceso emitido con su esquema y tiempo de validez en segundos. */
    record AccessToken(String accessToken, String tokenType, long expiresInSeconds) {

        @Override
        public String toString() {
            return "AccessToken[tokenType=" + tokenType
                    + ", expiresInSeconds=" + expiresInSeconds
                    + ", accessToken=REDACTED]";
        }
    }

    /** Resultado sellado de la autenticación sin revelar existencia de correo. */
    sealed interface Result permits Result.Authenticated, Result.InvalidCredentials {

        /** Credenciales válidas con el token emitido y la cuenta activa. */
        record Authenticated(AccessToken token, UserAccount.Active account) implements Result {
        }

        /** Credenciales inválidas por correo desconocido, contraseña errónea o cuenta borrada. */
        record InvalidCredentials() implements Result {
        }
    }
}
