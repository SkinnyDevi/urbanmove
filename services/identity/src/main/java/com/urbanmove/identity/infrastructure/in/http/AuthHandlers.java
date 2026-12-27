package com.urbanmove.identity.infrastructure.in.http;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.ports.in.account.DeleteCurrentUser;
import com.urbanmove.identity.architecture.ports.in.account.GetCurrentUser;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Manejadores HTTP del grupo `/auth/*` (registro, login, consulta y baja lógica propia). */
public final class AuthHandlers {

    private static final Logger log = LoggerFactory.getLogger(AuthHandlers.class);

    private final RegisterUser registerUser;
    private final AuthenticateUser authenticateUser;
    private final GetCurrentUser getCurrentUser;
    private final DeleteCurrentUser deleteCurrentUser;
    private final TokenVerifier tokenVerifier;
    private final RequestParser parser;

    public AuthHandlers(
            RegisterUser registerUser,
            AuthenticateUser authenticateUser,
            GetCurrentUser getCurrentUser,
            DeleteCurrentUser deleteCurrentUser,
            TokenVerifier tokenVerifier,
            RequestParser parser) {
        this.registerUser = Objects.requireNonNull(registerUser, "registerUser");
        this.authenticateUser = Objects.requireNonNull(authenticateUser, "authenticateUser");
        this.getCurrentUser = Objects.requireNonNull(getCurrentUser, "getCurrentUser");
        this.deleteCurrentUser = Objects.requireNonNull(deleteCurrentUser, "deleteCurrentUser");
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier");
        this.parser = Objects.requireNonNull(parser, "parser");
    }

    public void register(Context ctx) {
        tokenVerifier.verifyOptionalHeader(ctx.header("Authorization"));
        RequestParser.ParsedRegister parsed =
                parser.parseRegister(ctx.body(), ctx.header("Idempotency-Key"));

        RegisterUser.Result result = registerUser.execute(new RegisterUser.Command(
                parsed.email(),
                parsed.password(),
                parsed.fullName(),
                parsed.idempotencyKey(),
                UUID.fromString(IdentityHttpApi.correlationId(ctx))));

        switch (result) {
            case RegisterUser.Result.Created(var account) -> {
                log.atInfo()
                        .addKeyValue("userId", account.userId().value())
                        .log("User account registered");
                ctx.header("Location", "/users/" + account.userId().value());
                ctx.status(HttpStatus.CREATED).json(AuthResponses.fromAccount(account));
            }
            case RegisterUser.Result.Replayed(var account) ->
                    ctx.status(HttpStatus.OK).json(AuthResponses.fromAccount(account));
            case RegisterUser.Result.EmailAlreadyRegistered conflict -> throw ApiProblem.conflict(
                    "/problems/email-already-registered",
                    "Email already registered",
                    "An account with this email address is already registered.");
            case RegisterUser.Result.IdempotencyKeyReused conflict -> throw ApiProblem.conflict(
                    "/problems/idempotency-key-reused",
                    "Idempotency key reused",
                    "The provided Idempotency-Key was already used for a different request.");
        }
    }

    public void login(Context ctx) {
        RequestParser.ParsedLogin parsed = parser.parseLogin(ctx.body());

        AuthenticateUser.Result result = authenticateUser.execute(
                new AuthenticateUser.Command(parsed.email(), parsed.password()));

        switch (result) {
            case AuthenticateUser.Result.Authenticated(var token, var account) -> {
                log.atInfo()
                        .addKeyValue("userId", account.userId().value())
                        .log("User authenticated");
                ctx.status(HttpStatus.OK).json(AuthResponses.fromLogin(token, account));
            }
            case AuthenticateUser.Result.InvalidCredentials invalid -> throw ApiProblem.invalidCredentials();
        }
    }

    public void getCurrentUser(Context ctx) {
        Caller caller = IdentityHttpApi.caller(ctx);
        GetCurrentUser.Result result = getCurrentUser.execute(new GetCurrentUser.Query(caller));

        switch (result) {
            case GetCurrentUser.Result.Found(var account) ->
                    ctx.status(HttpStatus.OK).json(AuthResponses.fromAccount(account));
            case GetCurrentUser.Result.AccountDeleted deleted ->
                    throw ApiProblem.unauthorized("Account has been deleted.");
            case GetCurrentUser.Result.NotAUserAccount service ->
                    throw ApiProblem.unauthorized("Token does not belong to a user account.");
            case GetCurrentUser.Result.NotFound missing ->
                    throw ApiProblem.notFound("User account not found.");
        }
    }

    public void deleteCurrentUser(Context ctx) {
        Caller caller = IdentityHttpApi.caller(ctx);
        DeleteCurrentUser.Result result = deleteCurrentUser.execute(new DeleteCurrentUser.Command(caller));

        switch (result) {
            case DeleteCurrentUser.Result.Deleted deleted -> {
                if (caller instanceof Caller.Human human) {
                    log.atInfo()
                            .addKeyValue("userId", human.userId().value())
                            .log("User account soft-deleted");
                }
                ctx.status(HttpStatus.NO_CONTENT);
            }
            case DeleteCurrentUser.Result.AlreadyDeleted already -> ctx.status(HttpStatus.NO_CONTENT);
            case DeleteCurrentUser.Result.NotFound missing ->
                    throw ApiProblem.notFound("User account not found.");
            case DeleteCurrentUser.Result.Forbidden forbidden ->
                    throw ApiProblem.forbidden("Only human users with role 'user' can delete their account.");
            case DeleteCurrentUser.Result.LastAdminCannotBeDeleted lastAdmin ->
                    throw ApiProblem.lastAdmin();
        }
    }
}
