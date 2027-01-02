package com.urbanmove.zones;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.zones.application.GetZoneUseCase;
import com.urbanmove.zones.application.ListZonesUseCase;
import com.urbanmove.zones.application.SeedZonesUseCase;
import com.urbanmove.zones.infrastructure.ServiceConfig;
import com.urbanmove.zones.infrastructure.aws.AwsClients;
import com.urbanmove.zones.infrastructure.aws.StartupWait;
import com.urbanmove.zones.infrastructure.dynamo.DynamoZoneRepository;
import com.urbanmove.zones.infrastructure.dynamo.ZonesTable;
import com.urbanmove.zones.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.zones.infrastructure.seed.JsonZoneSeedSource;
import com.urbanmove.zones.interfaces.http.HealthCheckHandler;
import com.urbanmove.zones.interfaces.http.JwtVerifier;
import com.urbanmove.zones.interfaces.http.ZoneHandlers;
import com.urbanmove.zones.interfaces.http.ZonesHttpApi;
import io.javalin.Javalin;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Punto de entrada y composición del servicio. */
public final class ZonesApplication implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ZonesApplication.class);

    private final DynamoDbClient dynamo;
    private final Javalin http;

    private ZonesApplication(DynamoDbClient dynamo, Javalin http) {
        this.dynamo = dynamo;
        this.http = http;
    }

    public static void main(String[] args) {
        ZonesApplication app = start(ServiceConfig.fromEnvironment(System.getenv()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shutdown"));
    }

    public static ZonesApplication start(ServiceConfig config) {
        log.atInfo().addKeyValue("config", config.toString()).log("Starting");
        ObjectMapper json = new ObjectMapper();

        DynamoDbClient dynamo = AwsClients.dynamoDb(config);
        StartupWait.untilDynamoDbAnswers(dynamo);
        try {
            if (config.createTable()) {
                ZonesTable.createIfMissing(dynamo, config.tableName());
            }
            DynamoZoneRepository repository = new DynamoZoneRepository(dynamo, config.tableName(), Clock.systemUTC());

            SeedZonesUseCase seed =
                    new SeedZonesUseCase(JsonZoneSeedSource.fromLocation(config.seedFile(), json), repository);
            StartupWait.untilDynamoDbAccepts(seed::execute);
            ListZonesUseCase listZones = new ListZonesUseCase(repository);
            GetZoneUseCase getZone = new GetZoneUseCase(repository);

            Javalin http = ZonesHttpApi.create(
                    json,
                    new JwtVerifier(config.jwtSecret()),
                    new HealthCheckHandler(config.serviceName(),
                            List.of(new DynamoDbHealthCheck(dynamo, config.tableName()))),
                    new ZoneHandlers(listZones, getZone));
            http.start(config.port());
            log.atInfo().addKeyValue("port", http.port()).log("Zones service started");
            return new ZonesApplication(dynamo, http);
        } catch (RuntimeException e) {
            dynamo.close();
            throw e;
        }
    }

    public int port() {
        return http.port();
    }

    @Override
    public void close() {
        http.stop();
        dynamo.close();
        log.info("Zones service stopped");
    }
}
