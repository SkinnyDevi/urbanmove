package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.in.administration.GetUser;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.UserAccountResponse;
import com.urbanmove.identity.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /users/{userId}`. */
public final class GetUserHandler implements Handler {

    private final RequestParser parser;
    private final GetUser getUser;

    public GetUserHandler(RequestParser parser, GetUser getUser) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.getUser = Objects.requireNonNull(getUser, "getUser");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        UserId userId = parser.parseUserId(ctx.pathParam("userId"));
        switch (getUser.execute(new GetUser.Query(caller, userId))) {
            case GetUser.Result.Found(var account) ->
                    ctx.status(HttpStatus.OK).json(UserAccountResponse.from(account));
            case GetUser.Result.NotFound _ -> throw ApiProblem.notFound("User account not found.");
            case GetUser.Result.Forbidden _ ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
        }
    }
}
