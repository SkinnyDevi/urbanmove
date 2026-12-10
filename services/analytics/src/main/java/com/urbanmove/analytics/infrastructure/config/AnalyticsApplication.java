package com.urbanmove.analytics.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.DemandMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.FleetMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.MaintenanceMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.OperationsMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.ReservationsMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.RidesMartReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.SummaryReader;
import com.urbanmove.analytics.architecture.ports.out.persistence.UsersMartReader;
import com.urbanmove.analytics.architecture.usecases.demand.GetDemandDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.fleet.GetFleetDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.maintenance.GetMaintenanceDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.operations.GetOperationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.reservations.GetReservationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.rides.GetRidesDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.summary.GetAnalyticsSummaryUseCase;
import com.urbanmove.analytics.architecture.usecases.users.GetUsersDataMartUseCase;
import com.urbanmove.analytics.infrastructure.aws.AwsClients;
import com.urbanmove.analytics.infrastructure.aws.StartupWait;
import com.urbanmove.analytics.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.analytics.infrastructure.health.HealthCheckHandler;
import com.urbanmove.analytics.infrastructure.in.http.AnalyticsHandlers;
import com.urbanmove.analytics.infrastructure.in.http.AnalyticsHttpApi;
import com.urbanmove.analytics.infrastructure.in.http.RequestParser;
import com.urbanmove.analytics.infrastructure.in.http.TokenVerifier;
import com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoDemandMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoFleetMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoMaintenanceMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoOperationsMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoReservationsMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoRidesMartReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoSummaryReader;
import com.urbanmove.analytics.infrastructure.out.persistence.DynamoUsersMartReader;

import io.javalin.Javalin;

import java.time.Clock;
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
            Clock clock = Clock.systemUTC();

            awsHttp = AwsClients.httpClient();
            dynamo = AwsClients.dynamoDb(config.awsRegion(), config.endpoint(), awsHttp);
            StartupWait.untilDynamoDbAnswers(dynamo);
            if (config.createTable()) {
                AnalyticsTable.createIfMissing(dynamo, config.dynamoTable());
            }

            SummaryReader summaryReader = new DynamoSummaryReader(dynamo, config.dynamoTable());
            DemandMartReader demandReader = new DynamoDemandMartReader(dynamo, config.dynamoTable(), clock);
            FleetMartReader fleetReader = new DynamoFleetMartReader(dynamo, config.dynamoTable(), clock);
            MaintenanceMartReader maintenanceReader =
                    new DynamoMaintenanceMartReader(dynamo, config.dynamoTable(), clock);
            OperationsMartReader operationsReader =
                    new DynamoOperationsMartReader(dynamo, config.dynamoTable(), clock);
            RidesMartReader ridesReader = new DynamoRidesMartReader(dynamo, config.dynamoTable(), clock);
            ReservationsMartReader reservationsReader =
                    new DynamoReservationsMartReader(dynamo, config.dynamoTable(), clock);
            UsersMartReader usersReader = new DynamoUsersMartReader(dynamo, config.dynamoTable(), clock);

            GetAnalyticsSummary getSummary = new GetAnalyticsSummaryUseCase(summaryReader, clock);
            GetDemandDataMart getDemand = new GetDemandDataMartUseCase(demandReader);
            GetFleetDataMart getFleet = new GetFleetDataMartUseCase(fleetReader);
            GetMaintenanceDataMart getMaintenance = new GetMaintenanceDataMartUseCase(maintenanceReader);
            GetOperationsDataMart getOperations = new GetOperationsDataMartUseCase(operationsReader);
            GetRidesDataMart getRides = new GetRidesDataMartUseCase(ridesReader);
            GetReservationsDataMart getReservations = new GetReservationsDataMartUseCase(reservationsReader);
            GetUsersDataMart getUsers = new GetUsersDataMartUseCase(usersReader);

            HealthCheckHandler healthHandler = new HealthCheckHandler(
                    config.serviceName(),
                    List.of(new DynamoDbHealthCheck(dynamo, config.dynamoTable())));

            AnalyticsHandlers handlers = new AnalyticsHandlers(
                    getSummary,
                    getUsers,
                    getReservations,
                    getRides,
                    getFleet,
                    getMaintenance,
                    getOperations,
                    getDemand,
                    new RequestParser());

            http = AnalyticsHttpApi.create(
                    json,
                    new TokenVerifier(config.jwtSecret()),
                    healthHandler,
                    handlers);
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
