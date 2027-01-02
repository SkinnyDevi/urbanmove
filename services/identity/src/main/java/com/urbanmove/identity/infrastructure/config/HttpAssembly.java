package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.usecases.IdempotencyCheck;
import com.urbanmove.identity.architecture.usecases.RegistrationPreparer;
import com.urbanmove.identity.architecture.usecases.account.DeleteCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.GetCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.RegisterUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.GetUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.ListUsersUseCase;
import com.urbanmove.identity.architecture.usecases.administration.UpdateUserRolesUseCase;
import com.urbanmove.identity.architecture.usecases.authentication.AuthenticateUserUseCase;
import com.urbanmove.identity.infrastructure.health.HealthCheckHandler;
import com.urbanmove.identity.infrastructure.health.probe.DynamoDbHealthCheck;
import com.urbanmove.identity.infrastructure.health.probe.SnsHealthCheck;
import com.urbanmove.identity.infrastructure.in.http.IdentityHttpApi;
import com.urbanmove.identity.infrastructure.in.http.IdentityRoutes;
import com.urbanmove.identity.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.identity.infrastructure.in.http.endpoint.AuthenticateUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.DeleteCurrentUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.GetCurrentUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.GetUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.ListUsersHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.RegisterUserHandler;
import com.urbanmove.identity.infrastructure.in.http.endpoint.UpdateUserRolesHandler;
import com.urbanmove.identity.infrastructure.in.http.parsing.RequestParser;
import com.urbanmove.identity.infrastructure.out.security.NimbusTokenIssuer;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Montaje del servidor HTTP: cada ruta con su handler y su caso de uso. */
record HttpAssembly(
        ServiceConfig config,
        AwsResources aws,
        Persistence persistence,
        PasswordHasher passwordHasher,
        RegistrationPreparer preparer,
        ObjectMapper json,
        Clock clock) {

    Javalin createServer() {
        TokenVerifier tokenVerifier = new TokenVerifier(config.jwtSecret());
        return IdentityHttpApi.create(json, tokenVerifier, healthHandler(), routes(tokenVerifier));
    }

    private HealthCheckHandler healthHandler() {
        return new HealthCheckHandler(
                config.serviceName(),
                List.of(
                        new DynamoDbHealthCheck(aws.dynamo(), config.aws().dynamoTable()),
                        new SnsHealthCheck(aws.sns(), config.aws().eventsTopicArn())));
    }

    private IdentityRoutes routes(TokenVerifier tokenVerifier) {
        UserReader reader = persistence.reader();
        RequestParser parser = new RequestParser(json);
        return new IdentityRoutes(
                new RegisterUserHandler(tokenVerifier, parser, registerUser(reader)),
                new AuthenticateUserHandler(parser, new AuthenticateUserUseCase(
                        reader, passwordHasher, new NimbusTokenIssuer(config.jwtSecret()), clock)),
                new GetCurrentUserHandler(new GetCurrentUserUseCase(reader)),
                new DeleteCurrentUserHandler(
                        new DeleteCurrentUserUseCase(reader, persistence.deletionWriter(), clock)),
                new ListUsersHandler(new ListUsersUseCase(reader)),
                new GetUserHandler(parser, new GetUserUseCase(reader)),
                new UpdateUserRolesHandler(
                        parser, new UpdateUserRolesUseCase(reader, persistence.rolesWriter(), clock)));
    }

    private RegisterUserUseCase registerUser(UserReader reader) {
        return new RegisterUserUseCase(
                new IdempotencyCheck(persistence.idempotency(), reader),
                preparer,
                persistence.registrationWriter(),
                persistence.outbox(),
                () -> new UserId("usr-" + UUID.randomUUID()));
    }
}
