package com.urbanmove.reservations.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.usecases.events.ApplyRideFinishedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.ApplyRideStartedUseCase;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ActiveRideMarkerRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.ClosedReservationAuditRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherUserVehicleHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OtherVehicleUserHoldCompensationRule;
import com.urbanmove.reservations.architecture.usecases.events.started.rule.OwnVehicleHoldConversionRule;
import com.urbanmove.reservations.architecture.usecases.expiration.ExpireReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.expiration.SweepBudget;
import com.urbanmove.reservations.architecture.usecases.reservation.GetReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.GetVehicleHoldUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.ListReservationsUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.cancel.CancelReservationUseCase;
import com.urbanmove.reservations.architecture.usecases.reservation.create.CreateReservationUseCase;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.aws.StartupWait;
import com.urbanmove.reservations.infrastructure.health.AvailabilityHealthCheck;
import com.urbanmove.reservations.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.reservations.infrastructure.health.HealthCheckHandler;
import com.urbanmove.reservations.infrastructure.health.SnsHealthCheck;
import com.urbanmove.reservations.infrastructure.health.SqsHealthCheck;
import com.urbanmove.reservations.infrastructure.http.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.events.EventTranslator;
import com.urbanmove.reservations.infrastructure.in.events.SqsEventConsumer;
import com.urbanmove.reservations.infrastructure.in.http.RequestParser;
import com.urbanmove.reservations.infrastructure.in.http.ReservationHandlers;
import com.urbanmove.reservations.infrastructure.in.http.ReservationsHttpApi;
import com.urbanmove.reservations.infrastructure.in.http.TokenVerifier;
import com.urbanmove.reservations.infrastructure.out.availability.HttpAvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.infrastructure.out.events.SnsOutboxPublisher;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationCandidates;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoExpirationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoProcessedEvents;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationReader;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoReservationWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.DynamoRideEventWriter;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import com.urbanmove.reservations.infrastructure.out.persistence.transaction.TransactionItems;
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
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Raíz de composición y punto de entrada del servicio reservations (ADR-003 y ADR-008). */
public final class ReservationsApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ReservationsApplication.class);
    private static final int OUTBOX_RELAY_INTERVAL_SECONDS = 5;
    private static final Duration AVAILABILITY_HTTP_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration AVAILABILITY_RETRY_BASE_DELAY = Duration.ofMillis(100);

    private final Javalin http;
    private final SqsEventConsumer consumer;
    private final Thread consumerThread;
    private final SnsOutboxPublisher outboxPublisher;
    private final ScheduledExecutorService outboxScheduler;
    private final DynamoDbClient dynamo;
    private final SnsClient sns;
    private final SqsClient sqsHealth;
    private final SqsClient sqsConsumer;
    private final SdkHttpClient awsHttp;
    private final SdkHttpClient sqsConsumerHttp;

    private ReservationsApplication(
            Javalin http,
            SqsEventConsumer consumer,
            Thread consumerThread,
            SnsOutboxPublisher outboxPublisher,
            ScheduledExecutorService outboxScheduler,
            DynamoDbClient dynamo,
            SnsClient sns,
            SqsClient sqsHealth,
            SqsClient sqsConsumer,
            SdkHttpClient awsHttp,
            SdkHttpClient sqsConsumerHttp) {
        this.http = http;
        this.consumer = consumer;
        this.consumerThread = consumerThread;
        this.outboxPublisher = outboxPublisher;
        this.outboxScheduler = outboxScheduler;
        this.dynamo = dynamo;
        this.sns = sns;
        this.sqsHealth = sqsHealth;
        this.sqsConsumer = sqsConsumer;
        this.awsHttp = awsHttp;
        this.sqsConsumerHttp = sqsConsumerHttp;
    }

    public static void main(String[] args) {
        ReservationsApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static ReservationsApplication start(ServiceConfig config) {
        return start(config, Clock.systemUTC());
    }

    public static ReservationsApplication start(ServiceConfig config, Clock clock) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(clock, "clock");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting reservations service");

        SdkHttpClient awsHttp = null;
        SdkHttpClient sqsConsumerHttp = null;
        DynamoDbClient dynamo = null;
        SnsClient sns = null;
        SqsClient sqsHealth = null;
        SqsClient sqsConsumer = null;
        ScheduledExecutorService outboxScheduler = null;
        SqsEventConsumer consumer = null;
        Thread consumerThread = null;
        Javalin http = null;
        try {
            ObjectMapper json = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

            awsHttp = AwsClients.httpClient();
            sqsConsumerHttp = AwsClients.longPollingHttpClient(config.sqsWaitSeconds());
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            if (config.createTable()) {
                ReservationsTable.createIfMissing(dynamo, config.dynamoTable());
            }
            sns = AwsClients.sns(config.awsRegion(), config.endpoint(), awsHttp);
            sqsHealth = AwsClients.sqsHealth(config.awsRegion(), config.endpoint(), awsHttp);
            sqsConsumer = AwsClients.sqsConsumer(
                    config.awsRegion(), config.endpoint(), sqsConsumerHttp, config.sqsWaitSeconds());

            HttpClient availabilityHttp = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build();
            RequestContextHolder requestContextHolder = new RequestContextHolder();

            TransactionItems items = new TransactionItems(config.dynamoTable(), new EventEnvelopes(json));
            SnsOutboxPublisher outboxPublisher =
                    new SnsOutboxPublisher(dynamo, sns, config.dynamoTable(), config.eventsTopicArn());
            DynamoReservationReader reader =
                    new DynamoReservationReader(dynamo, config.dynamoTable(), config.listHistoryDays());
            DynamoReservationWriter writer =
                    new DynamoReservationWriter(dynamo, config.dynamoTable(), items);
            DynamoExpirationWriter expirationWriter =
                    new DynamoExpirationWriter(dynamo, config.dynamoTable(), items);
            DynamoRideEventWriter rideEventWriter =
                    new DynamoRideEventWriter(dynamo, config.dynamoTable(), items);
            DynamoIdempotencyStore idempotencyStore =
                    new DynamoIdempotencyStore(dynamo, config.dynamoTable());
            DynamoProcessedEvents processedEvents =
                    new DynamoProcessedEvents(dynamo, config.dynamoTable());
            HttpAvailabilityCatalog availabilityCatalog = new HttpAvailabilityCatalog(
                    availabilityHttp,
                    json,
                    config.availabilityUri(),
                    AVAILABILITY_HTTP_TIMEOUT,
                    AVAILABILITY_RETRY_BASE_DELAY,
                    requestContextHolder);

            CreateReservationUseCase createReservation = new CreateReservationUseCase(
                    reader,
                    writer,
                    expirationWriter,
                    idempotencyStore,
                    availabilityCatalog,
                    outboxPublisher,
                    () -> new ReservationId("res-" + UUID.randomUUID()),
                    UUID::randomUUID,
                    clock,
                    Duration.ofMinutes(config.reservationTtlMinutes()));
            GetReservationUseCase getReservation = new GetReservationUseCase(reader, clock);
            ListReservationsUseCase listReservations = new ListReservationsUseCase(reader, clock);
            CancelReservationUseCase cancelReservation = new CancelReservationUseCase(
                    reader, writer, expirationWriter, idempotencyStore, outboxPublisher, UUID::randomUUID, clock);
            GetVehicleHoldUseCase getVehicleHold = new GetVehicleHoldUseCase(reader, clock);
            ExpireReservationsUseCase expireReservations = new ExpireReservationsUseCase(
                    new DynamoExpirationCandidates(dynamo, config.dynamoTable()),
                    expirationWriter,
                    outboxPublisher,
                    UUID::randomUUID,
                    clock,
                    SweepBudget.standard());

            ApplyRideStartedUseCase applyRideStarted = new ApplyRideStartedUseCase(
                    reader,
                    rideEventWriter,
                    processedEvents,
                    outboxPublisher,
                    List.of(
                            new ActiveRideMarkerRule(),
                            new OwnVehicleHoldConversionRule(),
                            new OtherUserVehicleHoldCompensationRule(UUID::randomUUID),
                            new OtherVehicleUserHoldCompensationRule(UUID::randomUUID),
                            new ClosedReservationAuditRule()),
                    clock);
            ApplyRideFinishedUseCase applyRideFinished =
                    new ApplyRideFinishedUseCase(rideEventWriter, processedEvents, clock);

            ReservationHandlers handlers = new ReservationHandlers(
                    new RequestParser(json),
                    createReservation,
                    getReservation,
                    listReservations,
                    cancelReservation,
                    getVehicleHold,
                    expireReservations);

            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(
                            new DynamoDbHealthCheck(dynamo, config.dynamoTable()),
                            new SnsHealthCheck(sns, config.eventsTopicArn()),
                            new SqsHealthCheck(sqsHealth, config.eventsQueueUrl()),
                            new AvailabilityHealthCheck(availabilityHttp, config.availabilityUri())));

            http = ReservationsHttpApi.create(
                    json,
                    new TokenVerifier(config.jwtSecret()),
                    healthHandler,
                    requestContextHolder,
                    handlers);
            http.start(config.port());

            outboxScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "reservations-outbox-relay");
                t.setDaemon(true);
                return t;
            });
            outboxPublisher.start(outboxScheduler, OUTBOX_RELAY_INTERVAL_SECONDS);

            consumer = new SqsEventConsumer(
                    sqsConsumer,
                    config.eventsQueueUrl(),
                    config.sqsWaitSeconds(),
                    new EventTranslator(json),
                    applyRideStarted,
                    applyRideFinished);
            consumerThread = new Thread(consumer, "reservations-sqs-consumer");
            consumerThread.setDaemon(true);
            consumerThread.start();

            log.atInfo().addKeyValue("port", http.port()).log("Reservations service started");
            return new ReservationsApplication(
                    http,
                    consumer,
                    consumerThread,
                    outboxPublisher,
                    outboxScheduler,
                    dynamo,
                    sns,
                    sqsHealth,
                    sqsConsumer,
                    awsHttp,
                    sqsConsumerHttp);
        } catch (RuntimeException | Error failure) {
            stopConsumer(consumer, consumerThread);
            shutdownScheduler(outboxScheduler);
            closeQuietly(http);
            closeQuietly(sqsConsumer);
            closeQuietly(sqsHealth);
            closeQuietly(sns);
            closeQuietly(dynamo);
            closeQuietly(sqsConsumerHttp);
            closeQuietly(awsHttp);
            throw failure;
        }
    }

    public int port() {
        return http.port();
    }

    public int relayOutboxNow() {
        return outboxPublisher.relayPending();
    }

    @Override
    public void close() {
        stopConsumer(consumer, consumerThread);
        shutdownScheduler(outboxScheduler);
        closeQuietly(http);
        closeQuietly(sqsConsumer);
        closeQuietly(sqsHealth);
        closeQuietly(sns);
        closeQuietly(dynamo);
        closeQuietly(sqsConsumerHttp);
        closeQuietly(awsHttp);
        log.info("Reservations service stopped");
    }

    private static void stopConsumer(SqsEventConsumer consumer, Thread thread) {
        if (consumer != null) {
            consumer.stop();
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void shutdownScheduler(ScheduledExecutorService scheduler) {
        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                scheduler.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeQuietly(Javalin server) {
        if (server != null) {
            try {
                server.stop();
            } catch (RuntimeException _) {
                // Cierre seguro durante apagado o fallo de arranque.
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception _) {
                // Cierre seguro durante apagado o fallo de arranque.
            }
        }
    }
}
