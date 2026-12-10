package com.urbanmove.rides.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.ride.RidePricingRegistry;
import com.urbanmove.rides.architecture.usecases.ride.FinishRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.GetRideUseCase;
import com.urbanmove.rides.architecture.usecases.ride.ListRidesUseCase;
import com.urbanmove.rides.architecture.usecases.ride.StartRideUseCase;
import com.urbanmove.rides.infrastructure.aws.AwsClients;
import com.urbanmove.rides.infrastructure.aws.StartupWait;
import com.urbanmove.rides.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.rides.infrastructure.health.HealthCheckHandler;
import com.urbanmove.rides.infrastructure.health.HttpServiceHealthCheck;
import com.urbanmove.rides.infrastructure.health.SnsHealthCheck;
import com.urbanmove.rides.infrastructure.http.RequestContextHolder;
import com.urbanmove.rides.infrastructure.in.http.RequestParser;
import com.urbanmove.rides.infrastructure.in.http.RideHandlers;
import com.urbanmove.rides.infrastructure.in.http.RidesHttpApi;
import com.urbanmove.rides.infrastructure.in.http.TokenVerifier;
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
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;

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
        SdkHttpClient sdkHttp = AwsClients.httpClient();
        DynamoDbClient dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), sdkHttp);
        SnsClient sns = AwsClients.sns(config.awsRegion(), config.endpoint(), sdkHttp);
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(DEPENDENCY_TIMEOUT).build();
        RequestContextHolder requestContextHolder = new RequestContextHolder();

        ScheduledExecutorService outboxScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rides-outbox-relay");
            t.setDaemon(true);
            return t;
        });

        try {
            prepareInfrastructure(config, dynamo);

            EventEnvelopes envelopes = new EventEnvelopes(json);
            SnsOutboxPublisher outboxPublisher =
                    new SnsOutboxPublisher(dynamo, sns, config.dynamoTable(), config.eventsTopicArn());
            DynamoIdempotencyStore idempotencyStore =
                    new DynamoIdempotencyStore(dynamo, config.dynamoTable());
            DynamoRideReader rideReader = new DynamoRideReader(dynamo, config.dynamoTable());
            DynamoRideWriter rideWriter =
                    new DynamoRideWriter(dynamo, config.dynamoTable(), envelopes);

            HttpReservationsCatalog reservationsCatalog = new HttpReservationsCatalog(
                    httpClient,
                    json,
                    config.reservationsUri(),
                    DEPENDENCY_TIMEOUT,
                    RETRY_BASE_DELAY,
                    requestContextHolder::get);
            HttpAvailabilityCatalog availabilityCatalog = new HttpAvailabilityCatalog(
                    httpClient,
                    json,
                    config.availabilityUri(),
                    DEPENDENCY_TIMEOUT,
                    RETRY_BASE_DELAY,
                    requestContextHolder::get);
            HttpZonesCatalog zonesCatalog = new HttpZonesCatalog(
                    httpClient,
                    config.zonesUri(),
                    DEPENDENCY_TIMEOUT,
                    RETRY_BASE_DELAY,
                    requestContextHolder::get);

            RidePricingRegistry pricingRegistry = RidePricingRegistry.defaultRegistry();

            StartRideUseCase startRide = new StartRideUseCase(
                    idempotencyStore,
                    rideReader,
                    rideWriter,
                    reservationsCatalog,
                    availabilityCatalog,
                    outboxPublisher,
                    clock,
                    uuidGenerator);
            FinishRideUseCase finishRide = new FinishRideUseCase(
                    idempotencyStore,
                    rideReader,
                    rideWriter,
                    zonesCatalog,
                    pricingRegistry,
                    outboxPublisher,
                    clock,
                    uuidGenerator);
            GetRideUseCase getRide = new GetRideUseCase(rideReader);
            ListRidesUseCase listRides = new ListRidesUseCase(rideReader);

            RideHandlers handlers = new RideHandlers(
                    new RequestParser(json), startRide, finishRide, getRide, listRides);
            TokenVerifier tokenVerifier = new TokenVerifier(config.jwtSecret());
            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(
                            new DynamoDbHealthCheck(dynamo, config.dynamoTable()),
                            new SnsHealthCheck(sns, config.eventsTopicArn()),
                            new HttpServiceHealthCheck("reservations", httpClient, config.reservationsUri()),
                            new HttpServiceHealthCheck("availability", httpClient, config.availabilityUri()),
                            new HttpServiceHealthCheck("zones", httpClient, config.zonesUri())));

            Javalin app = RidesHttpApi.create(
                    json, tokenVerifier, healthHandler, requestContextHolder, handlers);
            app.start(config.port());
            outboxPublisher.start(outboxScheduler, OUTBOX_RELAY_INTERVAL_SECONDS);

            log.atInfo()
                    .addKeyValue("service", config.serviceName())
                    .addKeyValue("port", app.port())
                    .addKeyValue("table", config.dynamoTable())
                    .log("Service started");

            return new RuntimeComponents(app, outboxPublisher, outboxScheduler, dynamo, sns, sdkHttp);
        } catch (RuntimeException e) {
            shutdownExecutor(outboxScheduler);
            sns.close();
            dynamo.close();
            sdkHttp.close();
            throw e;
        }
    }

    private static void prepareInfrastructure(ServiceConfig config, DynamoDbClient dynamo) {
        StartupWait.untilDynamoDbAnswers(dynamo);
        if (config.createTable()) {
            RidesTable.createIfMissing(dynamo, config.dynamoTable());
        }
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
        private final DynamoDbClient dynamo;
        private final SnsClient sns;
        private final SdkHttpClient sdkHttp;

        RuntimeComponents(
                Javalin app,
                SnsOutboxPublisher outboxPublisher,
                ScheduledExecutorService outboxScheduler,
                DynamoDbClient dynamo,
                SnsClient sns,
                SdkHttpClient sdkHttp) {
            this.app = app;
            this.outboxPublisher = outboxPublisher;
            this.outboxScheduler = outboxScheduler;
            this.dynamo = dynamo;
            this.sns = sns;
            this.sdkHttp = sdkHttp;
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
            sns.close();
            dynamo.close();
            sdkHttp.close();
        }
    }
}
