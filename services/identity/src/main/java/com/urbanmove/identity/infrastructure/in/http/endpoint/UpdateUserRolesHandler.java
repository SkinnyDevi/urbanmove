package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.ports.in.administration.UpdateUserRoles;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.UserAccountResponse;
import com.urbanmove.identity.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `PUT /users/{userId}/roles`. */
public final class UpdateUserRolesHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(UpdateUserRolesHandler.class);

    private final RequestParser parser;
    private final UpdateUserRoles updateUserRoles;

    public UpdateUserRolesHandler(RequestParser parser, UpdateUserRoles updateUserRoles) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.updateUserRoles = Objects.requireNonNull(updateUserRoles, "updateUserRoles");
    }

    @Override
    public void handle(Context ctx) {
        Caller caller = RequestAttributes.caller(ctx);
        UserId userId = parser.parseUserId(ctx.pathParam("userId"));
        RoleSet roles = parser.parseUpdateUserRoles(ctx.body());
        answer(ctx, updateUserRoles.execute(new UpdateUserRoles.Command(caller, userId, roles)));
    }

    private static void answer(Context ctx, UpdateUserRoles.Result result) {
        switch (result) {
            case UpdateUserRoles.Result.Updated(var account) -> answerUpdated(ctx, account);
            case UpdateUserRoles.Result.NotFound _ -> throw ApiProblem.notFound("User account not found.");
            case UpdateUserRoles.Result.Forbidden _ ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
            case UpdateUserRoles.Result.InvalidState(var current, var action, var reason) ->
                    throw rejectedTransition(current, action, reason);
            case UpdateUserRoles.Result.ConcurrentUpdate _ -> throw ApiProblem.concurrentUpdate(
                    "The user account was modified concurrently; reload and retry.");
            case UpdateUserRoles.Result.LastAdminCannotBeRemoved _ -> throw ApiProblem.lastAdmin();
        }
    }

    private static void answerUpdated(Context ctx, ActiveAccount account) {
        log.atInfo()
                .addKeyValue("userId", account.userId().value())
                .addKeyValue("roles", account.roles().toValues())
                .log("User roles updated");
        ctx.status(HttpStatus.OK).json(UserAccountResponse.from(account));
    }

    private static ApiProblem rejectedTransition(UserAccount current, UserAccount.Action action, String reason) {
        String currentState = UserAccountResponse.statusOf(current);
        log.atInfo()
                .addKeyValue("userId", current.userId().value())
                .addKeyValue("currentState", currentState)
                .addKeyValue("action", action.name())
                .log("Invalid state transition rejected");
        return ApiProblem.invalidStateTransition(currentState, action.name(), reason);
    }
}
