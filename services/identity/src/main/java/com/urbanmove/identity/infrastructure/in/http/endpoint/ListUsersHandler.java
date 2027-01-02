package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.UserAccountPageResponse;
import com.urbanmove.identity.infrastructure.in.http.parsing.QueryParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;

/** `GET /users`. */
public final class ListUsersHandler implements Handler {

    private final ListUsers listUsers;

    public ListUsersHandler(ListUsers listUsers) {
        this.listUsers = Objects.requireNonNull(listUsers, "listUsers");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        QueryParser.ParsedListQuery query = QueryParser.parseListQuery(ctx::queryParam);
        switch (listUsers.execute(new ListUsers.Query(caller, query.filter(), query.page()))) {
            case ListUsers.Result.Listed(var page) ->
                    ctx.status(HttpStatus.OK).json(UserAccountPageResponse.from(page));
            case ListUsers.Result.InvalidCursor _ -> throw ApiProblem.validation("cursor", "must be a valid cursor");
            case ListUsers.Result.Forbidden _ ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
        }
    }
}
