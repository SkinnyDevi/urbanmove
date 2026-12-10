package com.urbanmove.analytics.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.analytics.infrastructure.aws.AwsClients;
import com.urbanmove.analytics.infrastructure.aws.StartupWait;
import com.urbanmove.analytics.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.analytics.infrastructure.health.HealthCheckHandler;
import com.urbanmove.analytics.infrastructure.in.http.AnalyticsHttpApi;
import com.urbanmove.analytics.infrastructure.in.http.TokenVerifier;
import com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable;
import io.javalin.Javalin;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Raíz de composición y punto de entrada del servicio analytics (ADR-003 y ADR-008). */
public final class AnalyticsApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsApplication.class);

    private final Javalin http;
    private final DynamoDbClient dynamo;
    private final SdkHttpClient awsHttp;

    private AnalyticsApplication(Javalin http, DynamoDbClient dynamo, SdkHttpClient awsHttp) {
        this.http = http;
        this.dynamo = dynamo;
        this.awsHttp = awsHttp;
    }

    public static void main(String[] args) {
        AnalyticsApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static AnalyticsApplication start(ServiceConfig config) {
        Objects.requireNonNull(config, "config");
        log.atInfo().addKeyValue("config", config.toString()).log("Starting analytics service");

        SdkHttpClient awsHttp = null;
        DynamoDbClient dynamo = null;
        Javalin http = null;
        try {
            ObjectMapper json = new ObjectMapper();
            awsHttp = AwsClients.httpClient();
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            if (config.createTable()) {
                AnalyticsTable.createIfMissing(dynamo, config.dynamoTable());
            }

            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(new DynamoDbHealthCheck(dynamo, config.dynamoTable())));

            http = AnalyticsHttpApi.create(
                    json,
                    new TokenVerifier(config.jwtSecret()),
                    healthHandler);
            http.start(config.port());

            log.atInfo().addKeyValue("port", http.port()).log("Analytics service started");
            return new AnalyticsApplication(http, dynamo, awsHttp);
        } catch (RuntimeException | Error failure) {
            closeQuietly(http);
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
        closeQuietly(dynamo);
        closeQuietly(awsHttp);
        log.info("Analytics service stopped");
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
