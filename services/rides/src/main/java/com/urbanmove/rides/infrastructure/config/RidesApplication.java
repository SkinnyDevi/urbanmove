package com.urbanmove.rides.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.ride.pricing.PerMinutePricingStrategy;
import com.urbanmove.rides.architecture.usecases.ride.GetRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.ListRidesUseCase;
import com.urbanmove.rides.architecture.usecases.ride.finish.FinishRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.start.StartRideUseCase;
import com.urbanmove.rides.infrastructure.aws.StartupWait;
import com.urbanmove.rides.infrastructure.health.HealthCheckHandler;
import com.urbanmove.rides.infrastructure.health.probe.DynamoDbHealthCheck;
import com.urbanmove.rides.infrastructure.health.probe.HttpServiceHealthCheck;
import com.urbanmove.rides.infrastructure.health.probe.SnsHealthCheck;
import com.urbanmove.rides.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.rides.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.rides.infrastructure.in.http.RideHandlers;
import com.urbanmove.rides.infrastructure.in.http.RidesHttpApi;
import com.urbanmove.rides.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.rides.infrastructure.in.http.parsing.RequestParser;
import com.urbanmove.rides.infrastructure.out.availability.HttpAvailabilityCatalog;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.rides.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.rides.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.rides.infrastructure.out.persistence.DynamoRideReader;
import com.urbanmove.rides.infrastructure.out.persistence.DynamoRideWriter;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
import com.urbanmove.rides.infrastructure.out.reservations.HttpReservationsCatalog;
import com.urbanmove.rides.infrastructure.out.zones.HttpZonesCatalog;
import io.javalin.Javalin;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Punto de entrada y raíz de composición del servicio `rides` (inyección manual por constructor). */
public final class RidesApplication {

    private static final Logger log = LoggerFactory.getLogger(RidesApplication.class);
    private static final Duration DEPENDENCY_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration RETRY_BASE_DELAY = Duration.ofMillis(100);
    private static final int OUTBOX_RELAY_INTERVAL_SECONDS = 5;

    private RidesApplication() {
    }

    public static void main(String[] args) {
        ServiceConfig config = ServiceConfig.fromEnvironment(System.getenv());
        RuntimeComponents components = start(config, Clock.systemUTC(), UUID::randomUUID);
        Runtime.getRuntime().addShutdownHook(new Thread(components::close, "rides-shutdown"));
    }

    public static RuntimeComponents start(
            ServiceConfig config, Clock clock, Supplier<UUID> uuidGenerator) {
        ObjectMapper json = new ObjectMapper();
        AwsResources aws = AwsResources.open(config);
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(DEPENDENCY_TIMEOUT).build();
        RequestContextHolder requestContext = new RequestContextHolder();
        ScheduledExecutorService outboxScheduler = createOutboxScheduler();

        try {
            prepareInfrastructure(config, aws.dynamo());
            Persistence persistence = createPersistence(config, aws, json);
            HttpClientSettings settings = new HttpClientSettings(
                    httpClient, DEPENDENCY_TIMEOUT, RETRY_BASE_DELAY, requestContext::get);
            Catalogs catalogs = createCatalogs(config, settings, json);
            RideHandlers handlers = createUseCases(persistence, catalogs, json, clock, uuidGenerator);
            Javalin app = startHttpServer(
                    config, json, requestContext, createHealthHandler(config, aws, httpClient), handlers);
            persistence.outbox().start(outboxScheduler, OUTBOX_RELAY_INTERVAL_SECONDS);
            logStarted(config, app.port());
            return new RuntimeComponents(app, persistence.outbox(), outboxScheduler, aws);
        } catch (RuntimeException e) {
            shutdownExecutor(outboxScheduler);
            aws.close();
            throw e;
        }
    }

    private static ScheduledExecutorService createOutboxScheduler() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "rides-outbox-relay");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void prepareInfrastructure(ServiceConfig config, DynamoDbClient dynamo) {
        StartupWait.untilDynamoDbAnswers(dynamo);
        if (config.createTable()) {
            RidesTable.createIfMissing(dynamo, config.dynamoTable());
        }
    }

    private static Persistence createPersistence(ServiceConfig config, AwsResources aws, ObjectMapper json) {
        String table = config.dynamoTable();
        return new Persistence(
                new DynamoIdempotencyStore(aws.dynamo(), table),
                new DynamoRideReader(aws.dynamo(), table),
                new DynamoRideWriter(aws.dynamo(), table, new EventEnvelopes(json)),
                new SnsOutboxPublisher(aws.dynamo(), aws.sns(), table, config.eventsTopicArn()));
    }

    private static Catalogs createCatalogs(ServiceConfig config, HttpClientSettings settings, ObjectMapper json) {
        return new Catalogs(
                new HttpReservationsCatalog(settings, json, config.reservationsUri()),
                new HttpAvailabilityCatalog(settings, json, config.availabilityUri()),
                new HttpZonesCatalog(settings, config.zonesUri()));
    }

    private static RideHandlers createUseCases(
            Persistence persistence,
            Catalogs catalogs,
            ObjectMapper json,
            Clock clock,
            Supplier<UUID> uuidGenerator) {
        StartRideUseCase startRide = new StartRideUseCase(
                persistence.idempotency(), persistence.reader(), persistence.writer(),
                catalogs.reservations(), catalogs.availability(),
                persistence.outbox(), clock, uuidGenerator);
        FinishRideUseCase finishRide = new FinishRideUseCase(
                persistence.idempotency(), persistence.reader(), persistence.writer(),
                catalogs.zones(), PerMinutePricingStrategy.standard(),
                persistence.outbox(), clock, uuidGenerator);
        return new RideHandlers(
                new RequestParser(json),
                startRide,
                finishRide,
                new GetRideUseCase(persistence.reader()),
                new ListRidesUseCase(persistence.reader()));
    }

    private static HealthCheckHandler createHealthHandler(
            ServiceConfig config, AwsResources aws, HttpClient httpClient) {
        return new HealthCheckHandler(
                config.serviceName(),
                List.of(
                        new DynamoDbHealthCheck(aws.dynamo(), config.dynamoTable()),
                        new SnsHealthCheck(aws.sns(), config.eventsTopicArn()),
                        new HttpServiceHealthCheck("reservations", httpClient, config.reservationsUri()),
                        new HttpServiceHealthCheck("availability", httpClient, config.availabilityUri()),
                        new HttpServiceHealthCheck("zones", httpClient, config.zonesUri())));
    }

    private static Javalin startHttpServer(
            ServiceConfig config,
            ObjectMapper json,
            RequestContextHolder requestContext,
            HealthCheckHandler healthHandler,
            RideHandlers handlers) {
        TokenVerifier tokenVerifier = new TokenVerifier(config.jwtSecret());
        Javalin app = RidesHttpApi.create(json, tokenVerifier, healthHandler, requestContext, handlers);
        app.start(config.port());
        return app;
    }

    private static void logStarted(ServiceConfig config, int port) {
        log.atInfo()
                .addKeyValue("service", config.serviceName())
                .addKeyValue("port", port)
                .addKeyValue("table", config.dynamoTable())
                .log("Service started");
    }

    private static void shutdownExecutor(ExecutorService executor) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** Recursos vivos del servicio para pruebas de integración y apagado limpio. */
    public static final class RuntimeComponents implements AutoCloseable {

        private final Javalin app;
        private final SnsOutboxPublisher outboxPublisher;
        private final ScheduledExecutorService outboxScheduler;
        private final AwsResources aws;

        RuntimeComponents(
                Javalin app,
                SnsOutboxPublisher outboxPublisher,
                ScheduledExecutorService outboxScheduler,
                AwsResources aws) {
            this.app = app;
            this.outboxPublisher = outboxPublisher;
            this.outboxScheduler = outboxScheduler;
            this.aws = aws;
        }

        public int port() {
            return app.port();
        }

        public SnsOutboxPublisher outboxPublisher() {
            return outboxPublisher;
        }

        @Override
        public void close() {
            app.stop();
            shutdownExecutor(outboxScheduler);
            aws.close();
        }
    }

    private record Persistence(
            DynamoIdempotencyStore idempotency,
            DynamoRideReader reader,
            DynamoRideWriter writer,
            SnsOutboxPublisher outbox) {}

    private record Catalogs(
            HttpReservationsCatalog reservations,
            HttpAvailabilityCatalog availability,
            HttpZonesCatalog zones) {}
}
