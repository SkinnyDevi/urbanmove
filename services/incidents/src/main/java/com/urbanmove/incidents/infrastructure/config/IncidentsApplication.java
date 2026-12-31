package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.infrastructure.aws.AwsClients;
import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.in.http.IncidentsHttpServer;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** El servicio en marcha: servidor HTTP, planificador del relé y sus conexiones. */
public final class IncidentsApplication implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(IncidentsApplication.class);

    private final IncidentsHttpServer server;
    private final RelayScheduler scheduler;
    private final Connections connections;

    private IncidentsApplication(IncidentsHttpServer server, RelayScheduler scheduler, Connections connections) {
        this.server = server;
        this.scheduler = scheduler;
        this.connections = connections;
    }

    public static void main(String[] args) {
        try {
            IncidentsApplication application = start(ServiceConfig.fromEnvironment(System.getenv()));
            Runtime.getRuntime().addShutdownHook(new Thread(application::close, "incidents-shutdown"));
        } catch (RuntimeException | Error failure) {
            log.atError().setCause(failure).log("Service could not start");
            System.exit(1);
        }
    }

    public static IncidentsApplication start(ServiceConfig config) {
        return start(config, Connections.open(config), ServiceTiming.standard());
    }

    /** Si algo falla, cierra todo lo que ya estaba abierto. */
    static IncidentsApplication start(ServiceConfig config, Connections connections, ServiceTiming timing) {
        try {
            prepareTable(config, connections.dynamo(), timing);
            IncidentsApplication application = startWork(config, connections, timing.sweeps());
            log.atInfo()
                    .addKeyValue("port", application.port())
                    .addKeyValue("table", config.table())
                    .log("Service started");
            return application;
        } catch (RuntimeException | Error failure) {
            connections.close();
            throw failure;
        }
    }

    public int port() {
        return server.port();
    }

    /** Las peticiones y el relé en curso comparten el mismo tiempo para terminar; después corta las conexiones. */
    @Override
    public void close() {
        log.atInfo().log("Service stopping");
        try (ExecutorService closing = Executors.newThreadPerTaskExecutor(Thread.ofPlatform().factory())) {
            closing.execute(server::close);
            closing.execute(scheduler::close);
        }
        connections.close();
        log.atInfo().log("Service stopped");
    }

    private static void prepareTable(ServiceConfig config, DynamoDbClient dynamo, ServiceTiming timing) {
        timing.startup().untilItSucceeds(() -> dynamo.listTables(request -> request.limit(1)));
        if (config.createTable()) {
            new IncidentsTable(dynamo, config.table()).createIfMissing();
        }
    }

    private static IncidentsApplication startWork(ServiceConfig config, Connections connections, SweepTiming sweeps) {
        CurrentRequest currentRequest = new CurrentRequest();
        ServiceAssembly assembly = new ServiceAssembly(config, connections, currentRequest, Clock.systemUTC());
        RelayPendingIncidents relay = assembly.relay();
        IncidentsHttpServer server = IncidentsHttpServer.start(
                config.port(), assembly.api(), currentRequest, sweeps.closingWait());
        try {
            return new IncidentsApplication(server, RelayScheduler.start(relay, sweeps), connections);
        } catch (RuntimeException | Error failure) {
            server.close();
            throw failure;
        }
    }

    /** Conexiones con la base de datos y con los demás servicios, que comparten todos los adaptadores. */
    record Connections(TimedHttpClient http, DynamoDbClient dynamo) implements AutoCloseable {

        static Connections open(ServiceConfig config) {
            return new Connections(
                    new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT),
                    new AwsClients(config.awsRegion(), config.awsEndpoint()).dynamoDb());
        }

        @Override
        public void close() {
            http.close();
            dynamo.close();
        }
    }

    /** Tiempos del arranque, de los barridos del relé y del cierre. */
    record ServiceTiming(StartupWait startup, SweepTiming sweeps) {

        static ServiceTiming standard() {
            return new ServiceTiming(StartupWait.standard(), SweepTiming.standard());
        }
    }
}
