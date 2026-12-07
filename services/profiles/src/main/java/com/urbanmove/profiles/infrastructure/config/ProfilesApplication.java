package com.urbanmove.profiles.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.profiles.architecture.ports.in.events.ApplyUserRegistered;
import com.urbanmove.profiles.architecture.ports.in.profile.DeleteMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetProfileByUserId;
import com.urbanmove.profiles.architecture.ports.in.profile.UpdateMyProfile;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileReader;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import com.urbanmove.profiles.architecture.ports.out.zones.ZoneCatalog;
import com.urbanmove.profiles.architecture.usecases.events.ApplyUserRegisteredUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.DeleteMyProfileUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.GetMyProfileUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.GetProfileByUserIdUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.UpdateMyProfileUseCase;
import com.urbanmove.profiles.infrastructure.aws.AwsClients;
import com.urbanmove.profiles.infrastructure.aws.StartupWait;
import com.urbanmove.profiles.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.profiles.infrastructure.health.HealthCheckHandler;
import com.urbanmove.profiles.infrastructure.health.SqsHealthCheck;
import com.urbanmove.profiles.infrastructure.health.ZonesHealthCheck;
import com.urbanmove.profiles.infrastructure.http.RequestContextHolder;
import com.urbanmove.profiles.infrastructure.in.events.EventTranslator;
import com.urbanmove.profiles.infrastructure.in.events.SqsEventConsumer;
import com.urbanmove.profiles.infrastructure.in.http.ProfileHandlers;
import com.urbanmove.profiles.infrastructure.in.http.ProfilesHttpApi;
import com.urbanmove.profiles.infrastructure.in.http.RequestParser;
import com.urbanmove.profiles.infrastructure.in.http.TokenVerifier;
import com.urbanmove.profiles.infrastructure.out.persistence.DynamoProcessedEvents;
import com.urbanmove.profiles.infrastructure.out.persistence.DynamoProfileReader;
import com.urbanmove.profiles.infrastructure.out.persistence.DynamoProfileWriter;
import com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable;
import com.urbanmove.profiles.infrastructure.out.zones.HttpZoneCatalog;
import io.javalin.Javalin;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Raíz de composición y punto de entrada del servicio profiles (ADR-003 y ADR-008). */
public final class ProfilesApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ProfilesApplication.class);
    private static final Duration ZONES_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration ZONES_RETRY_BASE_DELAY = Duration.ofMillis(100);

    private final Javalin http;
    private final SqsEventConsumer consumer;
    private final Thread consumerThread;
    private final DynamoDbClient dynamo;
    private final SqsClient sqsHealth;
    private final SqsClient sqsConsumer;
    private final SdkHttpClient awsHttp;
    private final SdkHttpClient sqsHttp;

    private ProfilesApplication(
            Javalin http,
            SqsEventConsumer consumer,
            Thread consumerThread,
            DynamoDbClient dynamo,
            SqsClient sqsHealth,
            SqsClient sqsConsumer,
            SdkHttpClient awsHttp,
            SdkHttpClient sqsHttp) {
        this.http = http;
        this.consumer = consumer;
        this.consumerThread = consumerThread;
        this.dynamo = dynamo;
        this.sqsHealth = sqsHealth;
        this.sqsConsumer = sqsConsumer;
        this.awsHttp = awsHttp;
        this.sqsHttp = sqsHttp;
    }

    public static void main(String[] args) {
        ProfilesApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static ProfilesApplication start(ServiceConfig config) {
        Objects.requireNonNull(config, "config");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting profiles service");

        SdkHttpClient awsHttp = null;
        SdkHttpClient sqsHttp = null;
        DynamoDbClient dynamo = null;
        SqsClient sqsHealth = null;
        SqsClient sqsConsumer = null;
        Javalin http = null;
        try {
            ObjectMapper json = new ObjectMapper();
            Clock clock = Clock.systemUTC();

            awsHttp = AwsClients.httpClient();
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            if (config.createTable()) {
                ProfilesTable.createIfMissing(dynamo, config.dynamoTable());
            }

            sqsHealth = AwsClients.sqsHealth(config.awsRegion(), config.endpoint(), awsHttp);
            sqsHttp = AwsClients.longPollingHttpClient(config.sqsWaitSeconds());
            sqsConsumer = AwsClients.sqsConsumer(
                    config.awsRegion(), config.endpoint(), sqsHttp, config.sqsWaitSeconds());

            HttpClient zonesHttp = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build();
            RequestContextHolder requestContextHolder = new RequestContextHolder();

            ProfileReader profileReader = new DynamoProfileReader(dynamo, config.dynamoTable());
            ProfileWriter profileWriter = new DynamoProfileWriter(dynamo, config.dynamoTable());
            ProcessedEvents processedEvents = new DynamoProcessedEvents(dynamo, config.dynamoTable());
            ZoneCatalog zoneCatalog = new HttpZoneCatalog(
                    zonesHttp,
                    config.zonesUri(),
                    ZONES_TIMEOUT,
                    ZONES_RETRY_BASE_DELAY,
                    requestContextHolder);

            ApplyUserRegistered applyUserRegistered =
                    new ApplyUserRegisteredUseCase(profileReader, profileWriter, processedEvents, clock);
            GetMyProfile getMyProfile = new GetMyProfileUseCase(profileReader);
            UpdateMyProfile updateMyProfile =
                    new UpdateMyProfileUseCase(profileReader, profileWriter, zoneCatalog, clock);
            DeleteMyProfile deleteMyProfile = new DeleteMyProfileUseCase(profileReader, profileWriter, clock);
            GetProfileByUserId getProfileByUserId = new GetProfileByUserIdUseCase(profileReader);

            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(
                            new DynamoDbHealthCheck(dynamo, config.dynamoTable()),
                            new SqsHealthCheck(sqsHealth, config.eventsQueueUrl()),
                            new ZonesHealthCheck(zonesHttp, config.zonesUri())));

            ProfileHandlers profileHandlers = new ProfileHandlers(
                    getMyProfile,
                    updateMyProfile,
                    deleteMyProfile,
                    getProfileByUserId,
                    new RequestParser(json));

            http = ProfilesHttpApi.create(
                    json,
                    new TokenVerifier(config.jwtSecret()),
                    healthHandler,
                    requestContextHolder,
                    profileHandlers);
            http.start(config.port());

            SqsEventConsumer consumer = new SqsEventConsumer(
                    sqsConsumer,
                    config.eventsQueueUrl(),
                    config.sqsWaitSeconds(),
                    new EventTranslator(json),
                    applyUserRegistered);
            Thread consumerThread = Thread.ofPlatform()
                    .name("sqs-consumer")
                    .daemon(true)
                    .start(consumer);

            log.atInfo().addKeyValue("port", http.port()).log("Profiles service started");
            return new ProfilesApplication(
                    http, consumer, consumerThread, dynamo, sqsHealth, sqsConsumer, awsHttp, sqsHttp);
        } catch (RuntimeException | Error failure) {
            closeQuietly(http);
            closeQuietly(sqsConsumer);
            closeQuietly(sqsHealth);
            closeQuietly(dynamo);
            closeQuietly(sqsHttp);
            closeQuietly(awsHttp);
            throw failure;
        }
    }

    public int port() {
        return http.port();
    }

    public int pollEventsOnce() {
        return consumer.pollOnce();
    }

    @Override
    public void close() {
        consumer.stop();
        closeQuietly(http);
        try {
            consumerThread.join(Duration.ofSeconds(25));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeQuietly(sqsConsumer);
        closeQuietly(sqsHealth);
        closeQuietly(dynamo);
        closeQuietly(sqsHttp);
        closeQuietly(awsHttp);
        log.info("Profiles service stopped");
    }

    private static void closeQuietly(Javalin server) {
        if (server != null) {
            try {
                server.stop();
            } catch (RuntimeException ignored) {
                // Cierre seguro durante apagado o fallo de arranque.
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Cierre seguro durante apagado o fallo de arranque.
            }
        }
    }
}
