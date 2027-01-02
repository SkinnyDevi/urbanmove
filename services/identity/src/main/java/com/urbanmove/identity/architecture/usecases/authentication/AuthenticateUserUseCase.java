package com.urbanmove.identity.architecture.usecases.authentication;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.ports.out.security.TokenIssuer;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: autenticar credenciales sin enumeración de correos y emitir un JWT. */
public final class AuthenticateUserUseCase implements AuthenticateUser {

    private final UserReader userReader;
    private final PasswordHasher passwordHasher;
    private final TokenIssuer tokenIssuer;
    private final Clock clock;

    public AuthenticateUserUseCase(
            UserReader userReader, PasswordHasher passwordHasher, TokenIssuer tokenIssuer, Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.tokenIssuer = Objects.requireNonNull(tokenIssuer, "tokenIssuer");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        return switch (userReader.findByEmail(command.email())) {
            case Lookup.Found<UserAccount>(ActiveAccount account) -> authenticate(account, command.password());
            case Lookup.NotFound<UserAccount> _, Lookup.Found<UserAccount>(DeletedAccount _) ->
                    rejectInConstantTime(command.password());
        };
    }

    private Result authenticate(ActiveAccount account, RawPassword password) {
        if (!passwordHasher.verify(password, account.passwordHash())) {
            return new Result.InvalidCredentials();
        }
        return new Result.Authenticated(tokenIssuer.issue(account, clock.instant()), account);
    }

    /** Sin cuenta activa se hace el mismo trabajo que con ella: el tiempo de respuesta no delata si el correo existe. */
    private Result rejectInConstantTime(RawPassword password) {
        passwordHasher.verifyDummy(password);
        return new Result.InvalidCredentials();
    }
}
