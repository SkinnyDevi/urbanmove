package com.urbanmove.reservations.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.usecases.events.ApplyRideFinishedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.ApplyRideStartedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ActiveRideMarkerRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ClosedReservationAuditRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherUserVehicleHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherVehicleUserHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OwnVehicleHoldConversionRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.RideStartedRule;
import com.urbanmove.reservations.architecture.usecases.expiration.ExpireReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.expiration.SweepBudget;
import com.urbanmove.reservations.architecture.usecases.reservation.GetReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.GetVehicleHoldUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.ListReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.cancel.CancelReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.create.CreateReservationUseCase;
import com.urbanmove.reservations.infrastructure.aws.StartupWait;
import com.urbanmove.reservations.infrastructure.health.HealthCheckHandler;
import com.urbanmove.reservations.infrastructure.health.probe.AvailabilityHealthCheck;
import com.urbanmove.reservations.infrastructure.health.probe.DynamoDbHealthCheck;
import com.urbanmove.reservations.infrastructure.health.probe.SnsHealthCheck;
import com.urbanmove.reservations.infrastructure.health.probe.SqsHealthCheck;
import com.urbanmove.reservations.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.reservations.infrastructure.http.context.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.events.EventTranslator;
import com.urbanmove.reservations.infrastructure.in.events.RideEventDispatcher;
import com.urbanmove.reservations.infrastructure.in.events.SqsEventConsumer;
import com.urbanmove.reservations.infrastructure.in.http.ReservationRoutes;
import com.urbanmove.reservations.infrastructure.in.http.ReservationsHttpApi;
import com.urbanmove.reservations.infrastructure.in.http.access.TokenVerifier;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CancelReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CreateReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ExpireReservationsHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetVehicleHoldHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ListReservationsHandler;
import com.urbanmove.reservations.infrastructure.in.http.parsing.RequestParser;
import com.urbanmove.reservations.infrastructure.out.availability.HttpAvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import io.javalin.Javalin;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Punto de entrada y raíz de composición del servicio `reservations` (inyección manual por constructor). */
public final class ReservationsApplication {

    private static final Logger log = LoggerFactory.getLogger(ReservationsApplication.class);
    private static final int OUTBOX_RELAY_INTERVAL_SECONDS = 5;
    private static final long SHUTDOWN_WAIT_MILLIS = 2_000L;
    private static final Duration AVAILABILITY_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration AVAILABILITY_HTTP_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration AVAILABILITY_RETRY_BASE_DELAY = Duration.ofMillis(100);

    private ReservationsApplication() {
    }

    public static void main(String[] args) {
        RuntimeComponents components = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(components::close, "shutdown"));
    }

    public static RuntimeComponents start(ServiceConfig config) {
        return start(config, Clock.systemUTC());
    }

    public static RuntimeComponents start(ServiceConfig config, Clock clock) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(clock, "clock");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting reservations service");
        OpenedResources resources = new OpenedResources();
        try {
            return assemble(config, clock, resources);
        } catch (RuntimeException | Error failure) {
            resources.close();
            throw failure;
        }
    }

    private static RuntimeComponents assemble(ServiceConfig config, Clock clock, OpenedResources resources) {
        ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        AwsResources aws = AwsResources.open(config, resources);
        prepareInfrastructure(config, aws.dynamo());
        HttpClient availabilityHttp =
                HttpClient.newBuilder().connectTimeout(AVAILABILITY_CONNECT_TIMEOUT).build();
        RequestContextHolder requestContext = new RequestContextHolder();
        Persistence persistence = Persistence.of(config, aws, json);
        HttpClientSettings settings = new HttpClientSettings(
                availabilityHttp, AVAILABILITY_HTTP_TIMEOUT, AVAILABILITY_RETRY_BASE_DELAY, requestContext::get);
        AvailabilityCatalog availability = new HttpAvailabilityCatalog(settings, json, config.availabilityUri());
        Javalin http = ReservationsHttpApi.create(
                json,
                new TokenVerifier(config.jwtSecret()),
                createHealthHandler(config, aws, availabilityHttp),
                requestContext,
                createRoutes(config, persistence, availability, json, clock));
        resources.register(http::stop);
        http.start(config.port());
        startOutboxRelay(persistence.outbox(), resources);
        startConsumer(config, aws, persistence, json, clock, resources);
        log.atInfo().addKeyValue("port", http.port()).log("Reservations service started");
        return new RuntimeComponents(http, persistence.outbox(), resources);
    }

    private static void prepareInfrastructure(ServiceConfig config, DynamoDbClient dynamo) {
        StartupWait.untilDynamoDbAnswers(dynamo);
        if (config.createTable()) {
            ReservationsTable.createIfMissing(dynamo, config.dynamoTable());
        }
    }

    private static ReservationRoutes createRoutes(
            ServiceConfig config,
            Persistence persistence,
            AvailabilityCatalog availability,
            ObjectMapper json,
            Clock clock) {
        ReservationReader reader = persistence.reader();
        RequestParser parser = new RequestParser(json);
        return new ReservationRoutes(
                new CreateReservationHandler(parser, new CreateReservationUseCase(
                        reader, persistence.writer(), persistence.expirations(), persistence.idempotency(),
                        availability, persistence.outbox(),
                        () -> new ReservationId("res-" + UUID.randomUUID()), UUID::randomUUID,
                        clock, Duration.ofMinutes(config.reservationTtlMinutes()))),
                new ListReservationsHandler(new ListReservationsUseCase(reader, clock)),
                new GetReservationHandler(parser, new GetReservationUseCase(reader, clock)),
                new CancelReservationHandler(parser, new CancelReservationUseCase(
                        reader, persistence.writer(), persistence.expirations(), persistence.idempotency(),
                        persistence.outbox(), UUID::randomUUID, clock)),
                new GetVehicleHoldHandler(parser, new GetVehicleHoldUseCase(reader, clock)),
                new ExpireReservationsHandler(parser, new ExpireReservationsUseCase(
                        persistence.candidates(), persistence.expirations(), persistence.outbox(),
                        UUID::randomUUID, clock, SweepBudget.standard())));
    }

    private static HealthCheckHandler createHealthHandler(
            ServiceConfig config, AwsResources aws, HttpClient availabilityHttp) {
        return new HealthCheckHandler(
                config.serviceName(),
                List.of(
                        new DynamoDbHealthCheck(aws.dynamo(), config.dynamoTable()),
                        new SnsHealthCheck(aws.sns(), config.eventsTopicArn()),
                        new SqsHealthCheck(aws.sqsHealth(), config.eventsQueueUrl()),
                        new AvailabilityHealthCheck(availabilityHttp, config.availabilityUri())));
    }

    private static void startOutboxRelay(SnsOutboxPublisher outbox, OpenedResources resources) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                task -> daemon(task, "reservations-outbox-relay"));
        resources.register(() -> {
            scheduler.shutdownNow();
            scheduler.awaitTermination(SHUTDOWN_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        });
        outbox.start(scheduler, OUTBOX_RELAY_INTERVAL_SECONDS);
    }

    private static void startConsumer(
            ServiceConfig config,
            AwsResources aws,
            Persistence persistence,
            ObjectMapper json,
            Clock clock,
            OpenedResources resources) {
        SqsEventConsumer consumer = new SqsEventConsumer(
                aws.sqsConsumer(),
                config.eventsQueueUrl(),
                config.sqsWaitSeconds(),
                new EventTranslator(json),
                createDispatcher(persistence, clock));
        Thread thread = daemon(consumer, "reservations-sqs-consumer");
        resources.register(() -> {
            consumer.stop();
            thread.interrupt();
            thread.join(SHUTDOWN_WAIT_MILLIS);
        });
        thread.start();
    }

    private static RideEventDispatcher createDispatcher(Persistence persistence, Clock clock) {
        return new RideEventDispatcher(
                new ApplyRideStartedUseCase(
                        persistence.reader(), persistence.rideEvents(), persistence.processedEvents(),
                        persistence.outbox(), rideStartedRules(), clock),
                new ApplyRideFinishedUseCase(persistence.rideEvents(), persistence.processedEvents(), clock));
    }

    private static List<RideStartedRule> rideStartedRules() {
        return List.of(
                new ActiveRideMarkerRule(),
                new OwnVehicleHoldConversionRule(),
                new OtherUserVehicleHoldCompensationRule(UUID::randomUUID),
                new OtherVehicleUserHoldCompensationRule(UUID::randomUUID),
                new ClosedReservationAuditRule());
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }
}
