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
        UserReader.SearchQuery searchQuery = new UserReader.SearchQuery(
                query.role(),
                query.status().map(ListUsersUseCase::toStateFilter),
                query.limit(),
                query.cursor());
        return switch (userReader.list(searchQuery)) {
            case UserReader.ListOutcome.Listed(UserReader.UserPage page) ->
                    new Result.Listed(new Page(page.items(), page.nextCursor()));
            case UserReader.ListOutcome.InvalidCursor invalid -> new Result.InvalidCursor();
        };
    }

    private static UserReader.StateFilter toStateFilter(AccountStateFilter filter) {
        return switch (filter) {
            case ACTIVE -> UserReader.StateFilter.ACTIVE;
            case DELETED -> UserReader.StateFilter.DELETED;
        };
    }
}
