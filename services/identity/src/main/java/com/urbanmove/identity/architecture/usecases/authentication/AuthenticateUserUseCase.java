package com.urbanmove.identity.architecture.usecases.authentication;

import com.urbanmove.identity.architecture.model.account.UserAccount;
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
            UserReader userReader,
            PasswordHasher passwordHasher,
            TokenIssuer tokenIssuer,
            Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.tokenIssuer = Objects.requireNonNull(tokenIssuer, "tokenIssuer");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        return switch (userReader.findByEmail(command.email())) {
            case Lookup.NotFound<UserAccount> missing -> {
                passwordHasher.verifyDummy(command.password());
                yield new Result.InvalidCredentials();
            }
            case Lookup.Found<UserAccount>(UserAccount.Deleted deleted) -> {
                passwordHasher.verifyDummy(command.password());
                yield new Result.InvalidCredentials();
            }
            case Lookup.Found<UserAccount>(UserAccount.Active active) -> {
                if (!passwordHasher.verify(command.password(), active.passwordHash())) {
                    yield new Result.InvalidCredentials();
                }
                TokenIssuer.IssuedToken issued = tokenIssuer.issue(active, clock.instant());
                AccessToken accessToken = new AccessToken(
                        issued.accessToken(), issued.tokenType(), issued.expiresInSeconds());
                yield new Result.Authenticated(accessToken, active);
            }
        };
    }
}
