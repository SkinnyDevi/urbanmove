package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.DeletedAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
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
            case Caller.Service _ -> new Result.NotAUserAccount();
            case Caller.Human human -> switch (userReader.findById(human.userId())) {
                case Lookup.NotFound<UserAccount> _ -> new Result.NotFound();
                case Lookup.Found<UserAccount>(ActiveAccount active) -> new Result.Found(active);
                case Lookup.Found<UserAccount>(DeletedAccount _) -> new Result.AccountDeleted();
            };
        };
    }
}
