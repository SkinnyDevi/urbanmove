package com.urbanmove.identity.architecture.usecases.administration;

import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.ports.in.administration.GetUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;

import java.util.Objects;

/** Caso de uso: consultar cualquier cuenta por identificador solo para administradores humanos. */
public final class GetUserUseCase implements GetUser {

    private final UserReader userReader;

    public GetUserUseCase(UserReader userReader) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
    }

    @Override
    public Result execute(Query query) {
        if (!query.caller().isHumanAdmin()) {
            return new Result.Forbidden();
        }
        return switch (userReader.findById(query.userId())) {
            case Lookup.Found<UserAccount>(UserAccount account) -> new Result.Found(account);
            case Lookup.NotFound<UserAccount> missing -> new Result.NotFound();
        };
    }
}
