package com.urbanmove.incidents.infrastructure.health;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.incidents.infrastructure.health.HealthCheck.ProbeResult;
import com.urbanmove.incidents.infrastructure.http.CorrelationFilter;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** `GET /health`: 503 solo si falla una dependencia crítica. */
public final class HealthCheckHandler implements Handler {

    private static final Logger log = LoggerFactory.getLogger(HealthCheckHandler.class);
    private static final Duration LIMIT = Duration.ofSeconds(2);

    private final String service;
    private final ParallelProbes probes;

    public HealthCheckHandler(String service, List<HealthCheck> checks) {
        this.service = Objects.requireNonNull(service, "service");
        this.probes = new ParallelProbes(List.copyOf(checks), LIMIT);
    }

    @Override
    public void handle(Context ctx) throws InterruptedException {
        List<CheckedDependency> dependencies = probes.run(CorrelationFilter.correlationIdOf(ctx.req()));
        dependencies.forEach(HealthCheckHandler::logIfDown);
        boolean blocked = dependencies.stream().anyMatch(CheckedDependency::isBlocking);
        ctx.status(blocked ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
                .contentType("application/json")
                .result(bodyOf(dependencies, blocked).toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void logIfDown(CheckedDependency dependency) {
        switch (dependency.result()) {
            case ProbeResult.Up ignored -> { }
            case ProbeResult.Down(var reason) -> log.atWarn()
                    .addKeyValue("dependency", dependency.check().name())
                    .addKeyValue("reason", reason)
                    .log("Dependency is down");
        }
    }

    private ObjectNode bodyOf(List<CheckedDependency> dependencies, boolean blocked) {
        ObjectNode body = JsonNodeFactory.instance.objectNode()
                .put("status", nameOf(!blocked))
                .put("service", service);
        ObjectNode checks = body.putObject("checks");
        for (CheckedDependency dependency : dependencies) {
            checks.put(dependency.check().name(), nameOf(dependency.isUp()));
        }
        return body;
    }

    private static String nameOf(boolean up) {
        return up ? "UP" : "DOWN";
    }

    /** Comprueba todas las dependencias a la vez, con un tiempo máximo para el conjunto. */
    private record ParallelProbes(List<HealthCheck> checks, Duration limit) {

        /** Interrumpe las que no terminan a tiempo, y eso cierra sus conexiones. */
        List<CheckedDependency> run(UUID correlationId) throws InterruptedException {
            List<Callable<ProbeResult>> probes = new ArrayList<>();
            for (HealthCheck check : checks) {
                probes.add(() -> check.probe(correlationId));
            }
            ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
            try {
                return resultsOf(threads.invokeAll(probes, limit.toNanos(), TimeUnit.NANOSECONDS));
            } finally {
                threads.shutdownNow();
            }
        }

        private List<CheckedDependency> resultsOf(List<Future<ProbeResult>> probes) {
            List<CheckedDependency> results = new ArrayList<>();
            for (int position = 0; position < checks.size(); position++) {
                results.add(new CheckedDependency(checks.get(position), resultOf(probes.get(position))));
            }
            return results;
        }

        private ProbeResult resultOf(Future<ProbeResult> probe) {
            return switch (probe.state()) {
                case SUCCESS -> probe.resultNow();
                case FAILED -> new ProbeResult.Down(probe.exceptionNow().toString());
                case CANCELLED, RUNNING -> new ProbeResult.Down("no answer in " + limit.toMillis() + " ms");
            };
        }
    }

    /** Dependencia ya comprobada. */
    private record CheckedDependency(HealthCheck check, ProbeResult result) {

        boolean isUp() {
            return result instanceof ProbeResult.Up;
        }

        /** Si impide trabajar al servicio. */
        boolean isBlocking() {
            return check.critical() && !isUp();
        }
    }
}
