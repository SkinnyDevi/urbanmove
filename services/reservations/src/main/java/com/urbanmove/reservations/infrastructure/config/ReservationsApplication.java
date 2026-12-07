package com.urbanmove.reservations.infrastructure.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.aws.StartupWait;
import com.urbanmove.reservations.infrastructure.health.AvailabilityHealthCheck;
import com.urbanmove.reservations.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.reservations.infrastructure.health.HealthCheckHandler;
import com.urbanmove.reservations.infrastructure.health.SnsHealthCheck;
import com.urbanmove.reservations.infrastructure.health.SqsHealthCheck;
import com.urbanmove.reservations.infrastructure.http.RequestContextHolder;
import com.urbanmove.reservations.infrastructure.in.http.ReservationsHttpApi;
import com.urbanmove.reservations.infrastructure.in.http.TokenVerifier;
import io.javalin.Javalin;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Raíz de composición y punto de entrada del servicio reservations (ADR-003 y ADR-008). */
public final class ReservationsApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ReservationsApplication.class);

    private final Javalin http;
    private final DynamoDbClient dynamo;
    private final SnsClient sns;
    private final SqsClient sqsHealth;
    private final SdkHttpClient awsHttp;

    private ReservationsApplication(
            Javalin http,
            DynamoDbClient dynamo,
            SnsClient sns,
            SqsClient sqsHealth,
            SdkHttpClient awsHttp) {
        this.http = http;
        this.dynamo = dynamo;
        this.sns = sns;
        this.sqsHealth = sqsHealth;
        this.awsHttp = awsHttp;
    }

    public static void main(String[] args) {
        ReservationsApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static ReservationsApplication start(ServiceConfig config) {
        Objects.requireNonNull(config, "config");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting reservations service");

        SdkHttpClient awsHttp = null;
        DynamoDbClient dynamo = null;
        SnsClient sns = null;
        SqsClient sqsHealth = null;
        Javalin http = null;
        try {
            ObjectMapper json = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

            awsHttp = AwsClients.httpClient();
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            sns = AwsClients.sns(config.awsRegion(), config.endpoint(), awsHttp);
            sqsHealth = AwsClients.sqsHealth(config.awsRegion(), config.endpoint(), awsHttp);

            HttpClient availabilityHttp = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build();
            RequestContextHolder requestContextHolder = new RequestContextHolder();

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
                    requestContextHolder);
            http.start(config.port());

            log.atInfo().addKeyValue("port", http.port()).log("Reservations service started");
            return new ReservationsApplication(http, dynamo, sns, sqsHealth, awsHttp);
        } catch (RuntimeException | Error failure) {
            closeQuietly(http);
            closeQuietly(sqsHealth);
            closeQuietly(sns);
            closeQuietly(dynamo);
            closeQuietly(awsHttp);
            throw failure;
        }
    }

    public int port() {
        return http.port();
    }

    @Override
    public void close() {
        closeQuietly(http);
        closeQuietly(sqsHealth);
        closeQuietly(sns);
        closeQuietly(dynamo);
        closeQuietly(awsHttp);
        log.info("Reservations service stopped");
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
