package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.ports.in.account.GetCurrentUser;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.UserAccountResponse;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /auth/me`. */
public final class GetCurrentUserHandler implements Handler {

    private final GetCurrentUser getCurrentUser;

    public GetCurrentUserHandler(GetCurrentUser getCurrentUser) {
        this.getCurrentUser = Objects.requireNonNull(getCurrentUser, "getCurrentUser");
    }

    @Override
    public void handle(Context ctx) {
        switch (getCurrentUser.execute(new GetCurrentUser.Query(RequestAttributes.caller(ctx)))) {
            case GetCurrentUser.Result.Found(var account) ->
                    ctx.status(HttpStatus.OK).json(UserAccountResponse.from(account));
            case GetCurrentUser.Result.AccountDeleted _ -> throw ApiProblem.unauthorized("Account has been deleted.");
            case GetCurrentUser.Result.NotAUserAccount _ ->
                    throw ApiProblem.unauthorized("Token does not belong to a user account.");
            case GetCurrentUser.Result.NotFound _ -> throw ApiProblem.notFound("User account not found.");
        }
    }
}
