package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.usecases.RegistrationPreparer;
import com.urbanmove.identity.infrastructure.aws.StartupWait;
import com.urbanmove.identity.infrastructure.out.events.OutboxRelay;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTableSetup;
import com.urbanmove.identity.infrastructure.out.security.Pbkdf2PasswordHasher;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Punto de entrada del microservicio `identity`: orden de arranque y de apagado. */
public final class IdentityApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(IdentityApplication.class);

    private final Javalin http;
    private final OutboxRelay relay;
    private final OpenedResources resources;

    private IdentityApplication(Javalin http, OutboxRelay relay, OpenedResources resources) {
        this.http = http;
        this.relay = relay;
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
        RegistrationPreparer preparer = new RegistrationPreparer(passwordHasher, UUID::randomUUID, clock);
        AwsResources aws = AwsResources.open(config.aws(), resources);
        prepareTable(config.aws(), aws.dynamo());
        Persistence persistence = Persistence.of(config.aws(), aws, json, clock);
        new DemoUserSeeding(config.seed(), persistence, preparer, json).run();

        ScheduledExecutorService relayScheduler = createRelayScheduler();
        // Se registra antes que HTTP para que al cerrar se pare después: primero dejan de entrar peticiones.
        resources.register(relayScheduler::shutdownNow);
        Javalin http = new HttpAssembly(config, aws, persistence, passwordHasher, preparer, json, clock).createServer();
        resources.register(http::stop);
        http.start(config.port());
        persistence.relay().start(relayScheduler, config.outboxRelaySeconds());
        log.atInfo().addKeyValue("port", http.port()).log("Identity service started");
        return new IdentityApplication(http, persistence.relay(), resources);
    }

    public int port() {
        return http.port();
    }

    /** Publica ya los eventos pendientes, sin esperar al relé. */
    public int relayPendingEvents() {
        return relay.relayPending();
    }

    @Override
    public void close() {
        resources.close();
        log.info("Identity service stopped");
    }

    private static void prepareTable(AwsConfig config, DynamoDbClient dynamo) {
        StartupWait.untilDynamoDbAnswers(dynamo);
        if (config.createTable()) {
            IdentityTableSetup.createIfMissing(dynamo, config.dynamoTable());
        }
    }

    private static ScheduledExecutorService createRelayScheduler() {
        return Executors.newSingleThreadScheduledExecutor(
                task -> Thread.ofPlatform().name("outbox-relay").daemon(true).unstarted(task));
    }
}
