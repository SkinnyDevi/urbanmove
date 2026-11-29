package com.urbanmove.acquisitions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.acquisitions.application.GetAcquisitionUseCase;
import com.urbanmove.acquisitions.application.ListAcquisitionsUseCase;
import com.urbanmove.acquisitions.application.RegisterAcquisitionUseCase;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import com.urbanmove.acquisitions.domain.VehicleId;
import com.urbanmove.acquisitions.infrastructure.ServiceConfig;
import com.urbanmove.acquisitions.infrastructure.aws.AwsClients;
import com.urbanmove.acquisitions.infrastructure.aws.StartupWait;
import com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable;
import com.urbanmove.acquisitions.infrastructure.dynamo.DynamoAcquisitionRepository;
import com.urbanmove.acquisitions.infrastructure.dynamo.DynamoAcquisitionSearch;
import com.urbanmove.acquisitions.infrastructure.events.EventEnvelopes;
import com.urbanmove.acquisitions.infrastructure.events.SnsOutboxPublisher;
import com.urbanmove.acquisitions.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.acquisitions.infrastructure.health.SnsHealthCheck;
import com.urbanmove.acquisitions.infrastructure.health.ZonesHealthCheck;
import com.urbanmove.acquisitions.infrastructure.zones.HttpZoneCatalog;
import com.urbanmove.acquisitions.interfaces.http.AcquisitionHandlers;
import com.urbanmove.acquisitions.interfaces.http.AcquisitionsHttpApi;
import com.urbanmove.acquisitions.interfaces.http.HealthCheckHandler;
import com.urbanmove.acquisitions.interfaces.http.JwtVerifier;
import io.javalin.Javalin;
import java.net.http.HttpClient;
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

/** Punto de entrada y composición del servicio acquisitions. */
public final class AcquisitionsApplication implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AcquisitionsApplication.class);

    private final Javalin http;
    private final ScheduledExecutorService scheduler;
    private final SnsOutboxPublisher publisher;
    private final List<AutoCloseable> resources;

    private AcquisitionsApplication(Javalin http, ScheduledExecutorService scheduler, SnsOutboxPublisher publisher,
                                    List<AutoCloseable> resources) {
        this.http = http;
        this.scheduler = scheduler;
        this.publisher = publisher;
        this.resources = resources;
    }

    public static void main(String[] args) {
        AcquisitionsApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static AcquisitionsApplication start(ServiceConfig config) {
        log.atInfo().addKeyValue("config", config.toString()).log("Starting");
        ObjectMapper json = new ObjectMapper();
        Clock clock = Clock.systemUTC();

        SdkHttpClient awsHttp = AwsClients.httpClient();
        DynamoDbClient dynamo = AwsClients.dynamoDb(config, awsHttp);
        StartupWait.untilDynamoDbAnswers(dynamo);
        SnsClient sns = AwsClients.sns(config, awsHttp);
        if (config.createTable()) {
            AcquisitionTable.createIfMissing(dynamo, config.tableName());
        }
        DynamoAcquisitionRepository repository =
                new DynamoAcquisitionRepository(dynamo, config.tableName(), new EventEnvelopes(json), clock);
        SnsOutboxPublisher publisher = new SnsOutboxPublisher(dynamo, sns, config.tableName(), config.eventsTopicArn());
        HttpClient zonesHttp = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        RegisterAcquisitionUseCase register = new RegisterAcquisitionUseCase(repository, repository, repository,
                new HttpZoneCatalog(zonesHttp, config.zonesUrl(), Duration.ofSeconds(3), Duration.ofMillis(200)),
                publisher, () -> new AcquisitionId("acq-" + shortId()), () -> new VehicleId("veh-" + shortId()),
                UUID::randomUUID, clock);
        Javalin http = AcquisitionsHttpApi.create(json, new JwtVerifier(config.jwtSecret()),
                new HealthCheckHandler(config.serviceName(), List.of(
                        new DynamoDbHealthCheck(dynamo, config.tableName()),
                        new SnsHealthCheck(sns, config.eventsTopicArn()),
                        new ZonesHealthCheck(zonesHttp, config.zonesUrl()))),
                new AcquisitionHandlers(register,
                        new ListAcquisitionsUseCase(new DynamoAcquisitionSearch(dynamo, config.tableName())),
                        new GetAcquisitionUseCase(repository), json));
        http.start(config.port());

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                r -> Thread.ofPlatform().name("outbox-relay").daemon(true).unstarted(r));
        publisher.start(scheduler, config.outboxRelaySeconds());

        log.atInfo().addKeyValue("port", http.port()).log("Acquisitions service started");
        return new AcquisitionsApplication(http, scheduler, publisher, List.of(dynamo, sns, awsHttp));
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public int port() {
        return http.port();
    }

    public int relayPendingEvents() {
        return publisher.relayPending();
    }

    @Override
    public void close() {
        http.stop();
        scheduler.shutdownNow();
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                log.warn("Error closing {}: {}", resource, e.getMessage());
            }
        }
        log.info("Acquisitions service stopped");
    }
}
