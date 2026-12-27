package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.ports.in.account.GetCurrentUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;

import java.util.Objects;

/** Caso de uso: consultar la cuenta activa del usuario autenticado. */
public final class GetCurrentUserUseCase implements GetCurrentUser {

    private final UserReader userReader;

    public GetCurrentUserUseCase(UserReader userReader) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
    }

    @Override
    public Result execute(Query query) {
        return switch (query.caller()) {
            case Caller.Service service -> new Result.NotAUserAccount();
            case Caller.Human human -> switch (userReader.findById(human.userId())) {
                case Lookup.NotFound<UserAccount> missing -> new Result.NotFound();
                case Lookup.Found<UserAccount>(UserAccount.Active active) -> new Result.Found(active);
                case Lookup.Found<UserAccount>(UserAccount.Deleted deleted) -> new Result.AccountDeleted();
            };
        };
    }
}
