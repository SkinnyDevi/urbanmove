package com.urbanmove.identity.architecture.usecases.administration;

import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import java.util.Objects;

/** Caso de uso: listar cuentas registradas solo para administradores humanos. */
public final class ListUsersUseCase implements ListUsers {

    private final UserReader userReader;

    public ListUsersUseCase(UserReader userReader) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
    }

    @Override
    public Result execute(Query query) {
        if (!query.caller().isHumanAdmin()) {
            return new Result.Forbidden();
        }
        return switch (userReader.list(query.filter(), query.page())) {
            case UserReader.ListOutcome.Listed(var page) -> new Result.Listed(page);
            case UserReader.ListOutcome.InvalidCursor _ -> new Result.InvalidCursor();
        };
    }
}
