package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.ParseResult;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.usecases.account.DeleteCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.GetCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.RegisterUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.GetUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.ListUsersUseCase;
import com.urbanmove.identity.architecture.usecases.administration.UpdateUserRolesUseCase;
import com.urbanmove.identity.architecture.usecases.authentication.AuthenticateUserUseCase;
import com.urbanmove.identity.architecture.usecases.seeding.SeedUsersUseCase;
import com.urbanmove.identity.infrastructure.aws.AwsClients;
import com.urbanmove.identity.infrastructure.aws.StartupWait;
import com.urbanmove.identity.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.identity.infrastructure.health.HealthCheckHandler;
import com.urbanmove.identity.infrastructure.health.SnsHealthCheck;
import com.urbanmove.identity.infrastructure.in.http.AuthHandlers;
import com.urbanmove.identity.infrastructure.in.http.IdentityHttpApi;
import com.urbanmove.identity.infrastructure.in.http.RequestParser;
import com.urbanmove.identity.infrastructure.in.http.TokenVerifier;
import com.urbanmove.identity.infrastructure.in.http.UserAdminHandlers;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoUserReader;
import com.urbanmove.identity.infrastructure.out.persistence.DynamoUserWriter;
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
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

/** Raíz de composición y punto de entrada del microservicio `identity` (inyección manual por constructor). */
public final class IdentityApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(IdentityApplication.class);

    private final Javalin http;
    private final ScheduledExecutorService scheduler;
    private final SdkHttpClient awsHttp;
    private final DynamoDbClient dynamo;
    private final SnsClient sns;
    private final SnsOutboxPublisher publisher;

    private IdentityApplication(
            Javalin http,
            ScheduledExecutorService scheduler,
            SdkHttpClient awsHttp,
            DynamoDbClient dynamo,
            SnsClient sns,
            SnsOutboxPublisher publisher) {
        this.http = http;
        this.scheduler = scheduler;
        this.awsHttp = awsHttp;
        this.dynamo = dynamo;
        this.sns = sns;
        this.publisher = publisher;
    }

    public static void main(String[] args) {
        IdentityApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static IdentityApplication start(ServiceConfig config) {
        Objects.requireNonNull(config, "config");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting identity service");

        ObjectMapper json = new ObjectMapper()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        Clock clock = Clock.systemUTC();

        SdkHttpClient awsHttp = null;
        DynamoDbClient dynamo = null;
        SnsClient sns = null;
        Javalin http = null;
        ScheduledExecutorService scheduler = null;

        try {
            awsHttp = AwsClients.httpClient();
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            sns = AwsClients.sns(config.awsRegion(), config.endpoint(), awsHttp);

            if (config.createTable()) {
                IdentityTable.createIfMissing(dynamo, config.dynamoTable());
            }

            EventEnvelopes envelopes = new EventEnvelopes(json);
            DynamoUserReader userReader = new DynamoUserReader(dynamo, config.dynamoTable());
            DynamoUserWriter userWriter = new DynamoUserWriter(dynamo, config.dynamoTable(), envelopes, clock);
            DynamoIdempotencyStore idempotencyStore = new DynamoIdempotencyStore(dynamo, config.dynamoTable());
            SnsOutboxPublisher publisher = new SnsOutboxPublisher(
                    dynamo, sns, config.dynamoTable(), config.eventsTopicArn());
            Pbkdf2PasswordHasher passwordHasher = new Pbkdf2PasswordHasher();
            NimbusTokenIssuer tokenIssuer = new NimbusTokenIssuer(config.jwtSecret());

            seedDemoUsersIfConfigured(
                    config, json, userReader, userWriter, passwordHasher, publisher, clock);

            RegisterUserUseCase registerUser = new RegisterUserUseCase(
                    userReader,
                    userWriter,
                    idempotencyStore,
                    passwordHasher,
                    publisher,
                    () -> new UserId("usr-" + UUID.randomUUID()),
                    UUID::randomUUID,
                    clock);
            AuthenticateUserUseCase authenticateUser = new AuthenticateUserUseCase(
                    userReader, passwordHasher, tokenIssuer, clock);
            GetCurrentUserUseCase getCurrentUser = new GetCurrentUserUseCase(userReader);
            DeleteCurrentUserUseCase deleteCurrentUser = new DeleteCurrentUserUseCase(
                    userReader, userWriter, clock);
            ListUsersUseCase listUsers = new ListUsersUseCase(userReader);
            GetUserUseCase getUser = new GetUserUseCase(userReader);
            UpdateUserRolesUseCase updateUserRoles = new UpdateUserRolesUseCase(
                    userReader, userWriter, clock);

            TokenVerifier tokenVerifier = new TokenVerifier(config.jwtSecret());
            RequestParser requestParser = new RequestParser(json);
            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(
                            new DynamoDbHealthCheck(dynamo, config.dynamoTable()),
                            new SnsHealthCheck(sns, config.eventsTopicArn())));
            AuthHandlers authHandlers = new AuthHandlers(
                    registerUser,
                    authenticateUser,
                    getCurrentUser,
                    deleteCurrentUser,
                    tokenVerifier,
                    requestParser);
            UserAdminHandlers adminHandlers = new UserAdminHandlers(
                    listUsers, getUser, updateUserRoles, requestParser);

            http = IdentityHttpApi.create(json, tokenVerifier, healthHandler, authHandlers, adminHandlers);
            http.start(config.port());

            scheduler = Executors.newSingleThreadScheduledExecutor(
                    r -> Thread.ofPlatform().name("outbox-relay").daemon(true).unstarted(r));
            publisher.start(scheduler, config.outboxRelaySeconds());

            log.atInfo().addKeyValue("port", http.port()).log("Identity service started");
            return new IdentityApplication(http, scheduler, awsHttp, dynamo, sns, publisher);
        } catch (RuntimeException e) {
            closeQuietly(http, scheduler, dynamo, sns, awsHttp);
            throw e;
        }
    }

    public int port() {
        return http.port();
    }

    public int relayPendingEvents() {
        return publisher.relayPending();
    }

    @Override
    public void close() {
        closeQuietly(http, scheduler, dynamo, sns, awsHttp);
        log.info("Identity service stopped");
    }

    private static void seedDemoUsersIfConfigured(
            ServiceConfig config,
            ObjectMapper json,
            DynamoUserReader userReader,
            DynamoUserWriter userWriter,
            Pbkdf2PasswordHasher passwordHasher,
            SnsOutboxPublisher publisher,
            Clock clock) {
        if (config.seedPassword().isEmpty()) {
            log.warn("SEED_USERS_PASSWORD is not configured; skipping demo user seeding");
            return;
        }
        NewPassword seedPassword = switch (NewPassword.parse(config.seedPassword().get())) {
            case ParseResult.Valid<NewPassword> valid -> valid.value();
            case ParseResult.Invalid<NewPassword> invalid -> throw new IllegalArgumentException(
                    "Invalid SEED_USERS_PASSWORD: " + invalid.reason());
        };
        JsonUserSeedSource seedSource = new JsonUserSeedSource(config.seedUsersFile(), json);
        SeedUsersUseCase seedUsers = new SeedUsersUseCase(
                seedSource, userReader, userWriter, passwordHasher, publisher, UUID::randomUUID, clock);
        SeedUsers.Result seeded = seedUsers.execute(new SeedUsers.Command(seedPassword, UUID.randomUUID()));
        log.atInfo()
                .addKeyValue("created", seeded.created())
                .addKeyValue("skipped", seeded.skipped())
                .log("Demo users seed completed");
    }

    private static void closeQuietly(
            Javalin http,
            ScheduledExecutorService scheduler,
            DynamoDbClient dynamo,
            SnsClient sns,
            SdkHttpClient awsHttp) {
        runQuietly(() -> {
            if (http != null) {
                http.stop();
            }
        });
        runQuietly(() -> {
            if (scheduler != null) {
                scheduler.shutdownNow();
            }
        });
        runQuietly(() -> {
            if (dynamo != null) {
                dynamo.close();
            }
        });
        runQuietly(() -> {
            if (sns != null) {
                sns.close();
            }
        });
        runQuietly(() -> {
            if (awsHttp != null) {
                awsHttp.close();
            }
        });
    }

    private static void runQuietly(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // Se intenta liberar el resto de recursos durante el cierre.
        }
    }
}
