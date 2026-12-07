package com.urbanmove.identity.infrastructure.in.http;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.in.administration.GetUser;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.in.administration.UpdateUserRoles;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Manejadores HTTP administrativos del grupo `/users/*` (solo administradores humanos). */
public final class UserAdminHandlers {

    private static final Logger log = LoggerFactory.getLogger(UserAdminHandlers.class);

    private final ListUsers listUsers;
    private final GetUser getUser;
    private final UpdateUserRoles updateUserRoles;
    private final RequestParser parser;

    public UserAdminHandlers(
            ListUsers listUsers,
            GetUser getUser,
            UpdateUserRoles updateUserRoles,
            RequestParser parser) {
        this.listUsers = Objects.requireNonNull(listUsers, "listUsers");
        this.getUser = Objects.requireNonNull(getUser, "getUser");
        this.updateUserRoles = Objects.requireNonNull(updateUserRoles, "updateUserRoles");
        this.parser = Objects.requireNonNull(parser, "parser");
    }

    public void listUsers(Context ctx) {
        Caller caller = IdentityHttpApi.caller(ctx);
        RequestParser.ParsedListUsersQuery parsed = parser.parseListUsersQuery(
                ctx.queryParam("role"),
                ctx.queryParam("status"),
                ctx.queryParam("limit"),
                ctx.queryParam("cursor"));

        ListUsers.Result result = listUsers.execute(new ListUsers.Query(
                caller, parsed.role(), parsed.status(), parsed.limit(), parsed.cursor()));

        switch (result) {
            case ListUsers.Result.Listed(var page) ->
                    ctx.status(HttpStatus.OK).json(AuthResponses.fromPage(page));
            case ListUsers.Result.InvalidCursor invalid ->
                    throw ApiProblem.validation(List.of(new ApiProblem.FieldError("cursor", "must be a valid cursor")));
            case ListUsers.Result.Forbidden forbidden ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
        }
    }

    public void getUser(Context ctx) {
        Caller caller = IdentityHttpApi.caller(ctx);
        UserId userId = parser.parseUserId(ctx.pathParam("userId"));

        GetUser.Result result = getUser.execute(new GetUser.Query(caller, userId));

        switch (result) {
            case GetUser.Result.Found(var account) ->
                    ctx.status(HttpStatus.OK).json(AuthResponses.fromAccount(account));
            case GetUser.Result.NotFound missing ->
                    throw ApiProblem.notFound("User account not found.");
            case GetUser.Result.Forbidden forbidden ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
        }
    }

    public void updateUserRoles(Context ctx) {
        Caller caller = IdentityHttpApi.caller(ctx);
        UserId userId = parser.parseUserId(ctx.pathParam("userId"));
        RoleSet roles = parser.parseUpdateUserRoles(ctx.body());

        UpdateUserRoles.Result result = updateUserRoles.execute(
                new UpdateUserRoles.Command(caller, userId, roles));

        switch (result) {
            case UpdateUserRoles.Result.Updated(var account) -> {
                log.atInfo()
                        .addKeyValue("userId", account.userId().value())
                        .addKeyValue("roles", account.roles().toValues())
                        .log("User roles updated");
                ctx.status(HttpStatus.OK).json(AuthResponses.fromAccount(account));
            }
            case UpdateUserRoles.Result.NotFound missing ->
                    throw ApiProblem.notFound("User account not found.");
            case UpdateUserRoles.Result.Forbidden forbidden ->
                    throw ApiProblem.forbidden("Only human administrators can manage user accounts.");
            case UpdateUserRoles.Result.InvalidState(var current, var action, var reason) -> {
                String currentState = AuthResponses.statusOf(current);
                log.atInfo()
                        .addKeyValue("userId", current.userId().value())
                        .addKeyValue("currentState", currentState)
                        .addKeyValue("action", action.name())
                        .log("Invalid state transition rejected");
                throw ApiProblem.invalidStateTransition(currentState, action.name(), reason);
            }
            case UpdateUserRoles.Result.ConcurrentUpdate conflict ->
                    throw ApiProblem.concurrentUpdate(
                            "The user account was modified concurrently; reload and retry.");
            case UpdateUserRoles.Result.LastAdminCannotBeRemoved lastAdmin ->
                    throw ApiProblem.lastAdmin();
        }
    }
}
