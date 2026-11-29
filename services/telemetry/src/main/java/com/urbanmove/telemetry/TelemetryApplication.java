package com.urbanmove.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetry.application.ApplyTelemetryEventUseCase;
import com.urbanmove.telemetry.application.GetTelemetryUseCase;
import com.urbanmove.telemetry.application.ListTelemetryUseCase;
import com.urbanmove.telemetry.application.RecordReadingsUseCase;
import com.urbanmove.telemetry.application.SeedFleetUseCase;
import com.urbanmove.telemetry.domain.BatteryPolicy;
import com.urbanmove.telemetry.infrastructure.ServiceConfig;
import com.urbanmove.telemetry.infrastructure.aws.AwsClients;
import com.urbanmove.telemetry.infrastructure.aws.StartupWait;
import com.urbanmove.telemetry.infrastructure.dynamo.DynamoReadingWriter;
import com.urbanmove.telemetry.infrastructure.dynamo.DynamoTelemetryEventWriter;
import com.urbanmove.telemetry.infrastructure.dynamo.DynamoTelemetryReader;
import com.urbanmove.telemetry.infrastructure.dynamo.DynamoTelemetrySearch;
import com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable;
import com.urbanmove.telemetry.infrastructure.events.EventEnvelopes;
import com.urbanmove.telemetry.infrastructure.events.EventTranslator;
import com.urbanmove.telemetry.infrastructure.events.SnsOutboxPublisher;
import com.urbanmove.telemetry.infrastructure.events.SqsEventConsumer;
import com.urbanmove.telemetry.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.telemetry.infrastructure.health.SnsHealthCheck;
import com.urbanmove.telemetry.infrastructure.health.SqsHealthCheck;
import com.urbanmove.telemetry.infrastructure.seed.JsonFleetSeedSource;
import com.urbanmove.telemetry.interfaces.http.HealthCheckHandler;
import com.urbanmove.telemetry.interfaces.http.JwtVerifier;
import com.urbanmove.telemetry.interfaces.http.TelemetryHandlers;
import com.urbanmove.telemetry.interfaces.http.TelemetryHttpApi;
import io.javalin.Javalin;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Punto de entrada y composición del servicio telemetry. */
public final class TelemetryApplication implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TelemetryApplication.class);

    private final Javalin http;
    private final SqsEventConsumer consumer;
    private final Thread consumerThread;
    private final ScheduledExecutorService scheduler;
    private final SnsOutboxPublisher publisher;
    private final List<AutoCloseable> resources;

    private TelemetryApplication(Javalin http, SqsEventConsumer consumer, Thread consumerThread,
                                 ScheduledExecutorService scheduler, SnsOutboxPublisher publisher,
                                 List<AutoCloseable> resources) {
        this.http = http;
        this.consumer = consumer;
        this.consumerThread = consumerThread;
        this.scheduler = scheduler;
        this.publisher = publisher;
        this.resources = resources;
    }

    public static void main(String[] args) {
        TelemetryApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static TelemetryApplication start(ServiceConfig config) {
        log.atInfo().addKeyValue("config", config.toString()).log("Starting");
        ObjectMapper json = new ObjectMapper();
        Clock clock = Clock.systemUTC();

        SdkHttpClient awsHttp = AwsClients.httpClient();
        SdkHttpClient sqsHttp = AwsClients.longPollingHttpClient(config.pollWaitSeconds());
        DynamoDbClient dynamo = AwsClients.dynamoDb(config, awsHttp);
        StartupWait.untilDynamoDbAnswers(dynamo);
        SnsClient sns = AwsClients.sns(config, awsHttp);
        SqsClient sqs = AwsClients.sqs(config, sqsHttp);
        if (config.createTable()) {
            TelemetryTable.createIfMissing(dynamo, config.tableName());
        }
        DynamoTelemetryReader reader = new DynamoTelemetryReader(dynamo, config.tableName());
        DynamoTelemetryEventWriter eventWriter = new DynamoTelemetryEventWriter(dynamo, config.tableName(), clock);
        SnsOutboxPublisher publisher = new SnsOutboxPublisher(dynamo, sns, config.tableName(), config.eventsTopicArn());
        config.seedFile().ifPresent(file -> new SeedFleetUseCase(new JsonFleetSeedSource(file, json), eventWriter).execute());

        RecordReadingsUseCase record = new RecordReadingsUseCase(reader,
                new DynamoReadingWriter(dynamo, config.tableName(), new EventEnvelopes(json)), publisher,
                BatteryPolicy.withThreshold(config.batteryLowThreshold()), UUID::randomUUID);
        Javalin http = TelemetryHttpApi.create(json, new JwtVerifier(config.jwtSecret()),
                new HealthCheckHandler(config.serviceName(), List.of(
                        new DynamoDbHealthCheck(dynamo, config.tableName()),
                        new SnsHealthCheck(sns, config.eventsTopicArn()),
                        new SqsHealthCheck(sqs, config.eventsQueueUrl()))),
                new TelemetryHandlers(record, new ListTelemetryUseCase(new DynamoTelemetrySearch(dynamo, config.tableName())),
                        new GetTelemetryUseCase(reader), json));
        http.start(config.port());

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                r -> Thread.ofPlatform().name("outbox-relay").daemon(true).unstarted(r));
        publisher.start(scheduler, config.outboxRelaySeconds());
        SqsEventConsumer consumer = new SqsEventConsumer(sqs, config.eventsQueueUrl(), config.pollWaitSeconds(),
                new EventTranslator(json), new ApplyTelemetryEventUseCase(reader, eventWriter, reader));
        Thread consumerThread = Thread.ofPlatform().name("sqs-consumer").daemon(true).start(consumer);

        log.atInfo().addKeyValue("port", http.port()).log("Telemetry service started");
        return new TelemetryApplication(http, consumer, consumerThread, scheduler, publisher,
                List.of(dynamo, sns, sqs, awsHttp, sqsHttp));
    }

    public int port() {
        return http.port();
    }

    public int relayPendingEvents() {
        return publisher.relayPending();
    }

    @Override
    public void close() {
        consumer.stop();
        http.stop();
        scheduler.shutdownNow();
        try {
            consumerThread.join(Duration.ofSeconds(25));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                log.warn("Error closing {}: {}", resource, e.getMessage());
            }
        }
        log.info("Telemetry service stopped");
    }
}
