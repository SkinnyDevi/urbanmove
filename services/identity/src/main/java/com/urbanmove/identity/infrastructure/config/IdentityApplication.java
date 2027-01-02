package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.ports.out.security.TokenIssuer;
import com.urbanmove.identity.architecture.usecases.account.DeleteCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.GetCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.RegisterUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.GetUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.ListUsersUseCase;
import com.urbanmove.identity.architecture.usecases.administration.UpdateUserRolesUseCase;
import com.urbanmove.identity.architecture.usecases.authentication.AuthenticateUserUseCase;
import com.urbanmove.identity.architecture.usecases.seeding.SeedUsersUseCase;
import com.urbanmove.identity.infrastructure.aws.StartupWait;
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
import com.urbanmove.identity.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.security.NimbusTokenIssuer;
import com.urbanmove.identity.infrastructure.out.security.Pbkdf2PasswordHasher;
import com.urbanmove.identity.infrastructure.out.seeding.JsonUserSeedSource;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Raíz de composición y punto de entrada del microservicio `identity` (inyección manual por constructor). */
public final class IdentityApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(IdentityApplication.class);

    private final Javalin http;
    private final SnsOutboxPublisher outbox;
    private final OpenedResources resources;

    private IdentityApplication(Javalin http, SnsOutboxPublisher outbox, OpenedResources resources) {
        this.http = http;
        this.outbox = outbox;
        this.resources = resources;
    }

    public static void main(String[] args) {
        IdentityApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static IdentityApplication start(ServiceConfig config) {
        Objects.requireNonNull(config, "config");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting identity service");
        OpenedResources resources = new OpenedResources();
        try {
            return assemble(config, resources);
        } catch (RuntimeException failure) {
            resources.close();
            throw failure;
        }
    }

    private static IdentityApplication assemble(ServiceConfig config, OpenedResources resources) {
        ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        Clock clock = Clock.systemUTC();
        PasswordHasher passwordHasher = new Pbkdf2PasswordHasher();
        AwsResources aws = AwsResources.open(config, resources);
        prepareTable(config, aws.dynamo());
        Persistence persistence = Persistence.of(config, aws, json, clock);
        seedDemoUsers(config, persistence, passwordHasher, json, clock);

        ScheduledExecutorService relay = createRelayScheduler();
        // Se registra antes que HTTP para que al cerrar se pare después: primero dejan de entrar peticiones.
        resources.register(relay::shutdownNow);
        Javalin http = createHttpServer(config, aws, persistence, passwordHasher, json, clock);
        resources.register(http::stop);
        http.start(config.port());
        persistence.outbox().start(relay, config.outboxRelaySeconds());
        log.atInfo().addKeyValue("port", http.port()).log("Identity service started");
        return new IdentityApplication(http, persistence.outbox(), resources);
    }

    public int port() {
        return http.port();
    }

    /** Publica ya los eventos pendientes, sin esperar al relé. */
    public int relayPendingEvents() {
        return outbox.relayPending();
    }

    @Override
    public void close() {
        resources.close();
        log.info("Identity service stopped");
    }

    private static void prepareTable(ServiceConfig config, DynamoDbClient dynamo) {
        StartupWait.untilDynamoDbAnswers(dynamo);
        if (config.createTable()) {
            IdentityTable.createIfMissing(dynamo, config.dynamoTable());
        }
    }

    private static void seedDemoUsers(
            ServiceConfig config,
            Persistence persistence,
            PasswordHasher passwordHasher,
            ObjectMapper json,
            Clock clock) {
        if (config.seedPassword().isEmpty()) {
            log.warn("SEED_USERS_PASSWORD is not configured; skipping demo user seeding");
            return;
        }
        NewPassword password = NewPassword.parse(config.seedPassword().get()).orThrow("SEED_USERS_PASSWORD");
        SeedUsers seedUsers = new SeedUsersUseCase(
                new JsonUserSeedSource(config.seedUsersFile(), json), persistence.reader(), persistence.seedWriter(),
                passwordHasher, persistence.outbox(), UUID::randomUUID, clock);
        SeedUsers.Result seeded = seedUsers.execute(new SeedUsers.Command(password, UUID.randomUUID()));
        log.atInfo()
                .addKeyValue("created", seeded.created())
                .addKeyValue("skipped", seeded.skipped())
                .log("Demo users seed completed");
    }

    private static Javalin createHttpServer(
            ServiceConfig config,
            AwsResources aws,
            Persistence persistence,
            PasswordHasher passwordHasher,
            ObjectMapper json,
            Clock clock) {
        TokenVerifier tokenVerifier = new TokenVerifier(config.jwtSecret());
        HealthCheckHandler healthHandler = new HealthCheckHandler(
                config.serviceName(),
                List.of(
                        new DynamoDbHealthCheck(aws.dynamo(), config.dynamoTable()),
                        new SnsHealthCheck(aws.sns(), config.eventsTopicArn())));
        TokenIssuer tokenIssuer = new NimbusTokenIssuer(config.jwtSecret());
        IdentityRoutes routes =
                createRoutes(persistence, passwordHasher, tokenIssuer, tokenVerifier, new RequestParser(json), clock);
        return IdentityHttpApi.create(json, tokenVerifier, healthHandler, routes);
    }

    private static IdentityRoutes createRoutes(
            Persistence persistence,
            PasswordHasher passwordHasher,
            TokenIssuer tokenIssuer,
            TokenVerifier tokenVerifier,
            RequestParser parser,
            Clock clock) {
        UserReader reader = persistence.reader();
        return new IdentityRoutes(
                new RegisterUserHandler(tokenVerifier, parser, new RegisterUserUseCase(
                        reader, persistence.registrationWriter(), persistence.idempotency(), passwordHasher,
                        persistence.outbox(), () -> new UserId("usr-" + UUID.randomUUID()), UUID::randomUUID, clock)),
                new AuthenticateUserHandler(
                        parser, new AuthenticateUserUseCase(reader, passwordHasher, tokenIssuer, clock)),
                new GetCurrentUserHandler(new GetCurrentUserUseCase(reader)),
                new DeleteCurrentUserHandler(
                        new DeleteCurrentUserUseCase(reader, persistence.deletionWriter(), clock)),
                new ListUsersHandler(new ListUsersUseCase(reader)),
                new GetUserHandler(parser, new GetUserUseCase(reader)),
                new UpdateUserRolesHandler(
                        parser, new UpdateUserRolesUseCase(reader, persistence.rolesWriter(), clock)));
    }

    private static ScheduledExecutorService createRelayScheduler() {
        return Executors.newSingleThreadScheduledExecutor(
                task -> Thread.ofPlatform().name("outbox-relay").daemon(true).unstarted(task));
    }
}
