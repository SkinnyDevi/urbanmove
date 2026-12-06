package com.urbanmove.history;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.history.application.GetUserHistoryUseCase;
import com.urbanmove.history.application.GetVehicleHistoryUseCase;
import com.urbanmove.history.application.ListHistoryEventsUseCase;
import com.urbanmove.history.application.RecordHistoryEventUseCase;
import com.urbanmove.history.infrastructure.ServiceConfig;
import com.urbanmove.history.infrastructure.aws.AwsClients;
import com.urbanmove.history.infrastructure.aws.StartupWait;
import com.urbanmove.history.infrastructure.dynamo.DynamoHistoryRepository;
import com.urbanmove.history.infrastructure.dynamo.HistoryTable;
import com.urbanmove.history.infrastructure.events.EventTranslator;
import com.urbanmove.history.infrastructure.events.SqsEventConsumer;
import com.urbanmove.history.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.history.infrastructure.health.SqsHealthCheck;
import com.urbanmove.history.interfaces.http.HealthCheckHandler;
import com.urbanmove.history.interfaces.http.HistoryHandlers;
import com.urbanmove.history.interfaces.http.HistoryHttpApi;
import com.urbanmove.history.interfaces.http.JwtVerifier;
import io.javalin.Javalin;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Punto de entrada y composición del servicio history. */
public final class HistoryApplication implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(HistoryApplication.class);

    private final Javalin http;
    private final SqsEventConsumer consumer;
    private final Thread consumerThread;
    private final SdkHttpClient awsHttp;
    private final SdkHttpClient sqsHttp;
    private final DynamoDbClient dynamo;
    private final SqsClient sqs;

    private HistoryApplication(Javalin http, SqsEventConsumer consumer, Thread consumerThread,
                               SdkHttpClient awsHttp, SdkHttpClient sqsHttp,
                               DynamoDbClient dynamo, SqsClient sqs) {
        this.http = http;
        this.consumer = consumer;
        this.consumerThread = consumerThread;
        this.awsHttp = awsHttp;
        this.sqsHttp = sqsHttp;
        this.dynamo = dynamo;
        this.sqs = sqs;
    }

    public static void main(String[] args) {
        HistoryApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static HistoryApplication start(ServiceConfig config) {
        log.atInfo().addKeyValue("config", config.toString()).log("Starting");
        ObjectMapper json = new ObjectMapper();
        Clock clock = Clock.systemUTC();

        SdkHttpClient awsHttp = AwsClients.httpClient();
        DynamoDbClient dynamo = AwsClients.dynamoDb(config, awsHttp);
        StartupWait.untilDynamoDbAnswers(dynamo);

        SdkHttpClient sqsHttp = AwsClients.longPollingHttpClient(config.pollWaitSeconds());
        SqsClient sqs = AwsClients.sqs(config, sqsHttp);
        if (config.createTable()) {
            HistoryTable.createIfMissing(dynamo, config.tableName());
        }
        DynamoHistoryRepository repository = new DynamoHistoryRepository(dynamo, config.tableName());

        RecordHistoryEventUseCase recordUseCase = new RecordHistoryEventUseCase(repository, repository, clock);
        HistoryHandlers handlers = new HistoryHandlers(
                new ListHistoryEventsUseCase(repository),
                new GetVehicleHistoryUseCase(repository),
                new GetUserHistoryUseCase(repository),
                json);

        Javalin http = HistoryHttpApi.create(
                json,
                new JwtVerifier(config.jwtSecret()),
                new HealthCheckHandler(config.serviceName(), List.of(
                        new DynamoDbHealthCheck(dynamo, config.tableName()),
                        new SqsHealthCheck(sqs, config.eventsQueueUrl()))),
                handlers);
        http.start(config.port());

        SqsEventConsumer consumer = new SqsEventConsumer(
                sqs, config.eventsQueueUrl(), config.pollWaitSeconds(),
                new EventTranslator(json), recordUseCase);
        Thread consumerThread = Thread.ofPlatform().name("sqs-consumer").daemon(true).start(consumer);

        log.atInfo().addKeyValue("port", http.port()).log("History service started");
        return new HistoryApplication(http, consumer, consumerThread, awsHttp, sqsHttp, dynamo, sqs);
    }

    public int port() {
        return http.port();
    }

    @Override
    public void close() {
        consumer.stop();
        http.stop();
        try {
            consumerThread.join(Duration.ofSeconds(25));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        dynamo.close();
        sqs.close();
        awsHttp.close();
        sqsHttp.close();
        log.info("History service stopped");
    }
}
