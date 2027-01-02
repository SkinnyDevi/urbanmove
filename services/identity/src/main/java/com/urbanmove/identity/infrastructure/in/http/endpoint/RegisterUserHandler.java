package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.infrastructure.in.http.access.RequestAttributes;
import com.urbanmove.identity.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.UserAccountResponse;
import com.urbanmove.identity.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /auth/register`. */
public final class RegisterUserHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(RegisterUserHandler.class);

    private final TokenVerifier tokenVerifier;
    private final RequestParser parser;
    private final RegisterUser registerUser;

    public RegisterUserHandler(TokenVerifier tokenVerifier, RequestParser parser, RegisterUser registerUser) {
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier");
        this.parser = Objects.requireNonNull(parser, "parser");
        this.registerUser = Objects.requireNonNull(registerUser, "registerUser");
    }

    /** La ruta es pública, pero un `Authorization` inválido se rechaza con `401` antes de mirar el cuerpo. */
    @Override
    public void handle(Context ctx) {
        tokenVerifier.verifyOptionalHeader(ctx.header("Authorization"));
        RequestParser.ParsedRegister parsed = parser.parseRegister(ctx.body(), ctx.header("Idempotency-Key"));
        answer(ctx, registerUser.execute(new RegisterUser.Command(
                parsed.email(),
                parsed.password(),
                parsed.fullName(),
                parsed.idempotencyKey(),
                UUID.fromString(RequestAttributes.correlationId(ctx)))));
    }

    private static void answer(Context ctx, RegisterUser.Result result) {
        switch (result) {
            case RegisterUser.Result.Created(var account) -> answerCreated(ctx, account);
            case RegisterUser.Result.Replayed(var account) ->
                    ctx.status(HttpStatus.OK).json(UserAccountResponse.from(account));
            case RegisterUser.Result.EmailAlreadyRegistered _ -> throw ApiProblem.conflict(
                    "/problems/email-already-registered",
                    "Email already registered",
                    "An account with this email address is already registered.");
            case RegisterUser.Result.IdempotencyKeyReused _ -> throw ApiProblem.conflict(
                    "/problems/idempotency-key-reused",
                    "Idempotency key reused",
                    "The provided Idempotency-Key was already used for a different request.");
        }
    }

    private static void answerCreated(Context ctx, ActiveAccount account) {
        String userId = account.userId().value();
        log.atInfo().addKeyValue("userId", userId).log("User account registered");
        ctx.status(HttpStatus.CREATED)
                .header("Location", "/users/" + userId)
                .json(UserAccountResponse.from(account));
    }
}
