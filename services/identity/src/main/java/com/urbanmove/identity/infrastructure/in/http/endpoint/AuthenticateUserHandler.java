package com.urbanmove.identity.infrastructure.in.http.endpoint;

import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import com.urbanmove.identity.infrastructure.in.http.answer.LoginResponse;
import com.urbanmove.identity.infrastructure.in.http.parsing.RequestParser;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `POST /auth/login`. */
public final class AuthenticateUserHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(AuthenticateUserHandler.class);

    private final RequestParser parser;
    private final AuthenticateUser authenticateUser;

    public AuthenticateUserHandler(RequestParser parser, AuthenticateUser authenticateUser) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.authenticateUser = Objects.requireNonNull(authenticateUser, "authenticateUser");
    }

    @Override
    public void handle(Context ctx) {
        RequestParser.ParsedLogin parsed = parser.parseLogin(ctx.body());
        switch (authenticateUser.execute(new AuthenticateUser.Command(parsed.email(), parsed.password()))) {
            case AuthenticateUser.Result.Authenticated(var token, var account) -> {
                log.atInfo().addKeyValue("userId", account.userId().value()).log("User authenticated");
                ctx.status(HttpStatus.OK).json(LoginResponse.from(token, account));
            }
            case AuthenticateUser.Result.InvalidCredentials _ -> throw ApiProblem.invalidCredentials();
        }
    }
}
